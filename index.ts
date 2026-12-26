
interface Env {
  DB: D1Database;
  XXXCORE_ADMIN_SECRET: string;
  ZIVPN_SYNC_TOKEN?: string;
  ZIVPN_SYNC_ENCRYPTION_KEY?: string;
  ASSETS: Fetcher;
}

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Cache-Control": "no-store",
    },
  });
}

async function sha256(value: string): Promise<string> {
  const bytes = new TextEncoder().encode(value);
  const digest = await crypto.subtle.digest("SHA-256", bytes);

  return Array.from(new Uint8Array(digest))
    .map(b => b.toString(16).padStart(2, "0"))
    .join("");
}

function randomToken(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(32));

  return Array.from(bytes)
    .map(b => b.toString(16).padStart(2, "0"))
    .join("");
}

function constantTimeEqual(a: string, b: string): boolean {
  const length = Math.max(a.length, b.length);
  let difference = a.length ^ b.length;

  for (let i = 0; i < length; i++) {
    difference |= (a.charCodeAt(i) || 0) ^ (b.charCodeAt(i) || 0);
  }

  return difference === 0;
}

async function hashPassword(password: string): Promise<string> {
  const encoder = new TextEncoder();
  const salt = crypto.getRandomValues(new Uint8Array(16));
  const iterations = 100000;

  const key = await crypto.subtle.importKey(
    "raw",
    encoder.encode(password),
    "PBKDF2",
    false,
    ["deriveBits"]
  );

  const bits = await crypto.subtle.deriveBits(
    {
      name: "PBKDF2",
      salt,
      iterations,
      hash: "SHA-256",
    },
    key,
    256
  );

  const saltHex = Array.from(salt)
    .map(b => b.toString(16).padStart(2, "0"))
    .join("");

  const hashHex = Array.from(new Uint8Array(bits))
    .map(b => b.toString(16).padStart(2, "0"))
    .join("");

  return `pbkdf2$${iterations}$${saltHex}$${hashHex}`;
}

async function verifyPassword(
  password: string,
  storedHash: string
): Promise<boolean> {
  try {
    const parts = storedHash.split("$");

    if (parts.length !== 4 || parts[0] !== "pbkdf2") {
      return false;
    }

    const iterations = Number(parts[1]);
    const saltHex = parts[2];
    const expectedHash = parts[3];

    if (
      !Number.isInteger(iterations) ||
      iterations !== 100000 ||
      !/^[a-f0-9]{32}$/i.test(saltHex) ||
      !/^[a-f0-9]{64}$/i.test(expectedHash)
    ) {
      return false;
    }

    const salt = new Uint8Array(
      saltHex.match(/.{2}/g)!.map(byte => parseInt(byte, 16))
    );

    const key = await crypto.subtle.importKey(
      "raw",
      new TextEncoder().encode(password),
      "PBKDF2",
      false,
      ["deriveBits"]
    );

    const bits = await crypto.subtle.deriveBits(
      {
        name: "PBKDF2",
        salt,
        iterations,
        hash: "SHA-256",
      },
      key,
      256
    );

    const calculatedHash = Array.from(
      new Uint8Array(bits)
    )
      .map(byte => byte.toString(16).padStart(2, "0"))
      .join("");

    return constantTimeEqual(
      calculatedHash,
      expectedHash
    );
  } catch {
    return false;
  }
}

/**
 * Shared D1-backed IP rate limiter. Only a one-way hash of the scope and
 * client IP is stored; no raw IP address is persisted in the attempts table.
 */
async function checkIpRateLimit(
  env: Env,
  request: Request,
  scope: string,
  maxAttempts: number,
  windowSeconds: number,
  recordAttempt = true
): Promise<{ allowed: boolean; retryAfter: number }> {
  const now = Math.floor(Date.now() / 1000);
  const ip = request.headers.get("CF-Connecting-IP") || "unknown";
  const attemptKey = await sha256(`xxxcore-rate:${scope}:${ip}`);

  if (recordAttempt) {
    await env.DB.prepare(
    `INSERT INTO client_login_attempts (
       attempt_key, attempts, window_started_at, blocked_until, updated_at
     )
     VALUES (?, 1, ?, 0, ?)
     ON CONFLICT(attempt_key) DO UPDATE SET
       attempts = CASE
         WHEN client_login_attempts.blocked_until > ? THEN client_login_attempts.attempts
         WHEN client_login_attempts.window_started_at <= ? THEN 1
         ELSE client_login_attempts.attempts + 1
       END,
       window_started_at = CASE
         WHEN client_login_attempts.blocked_until > ? THEN client_login_attempts.window_started_at
         WHEN client_login_attempts.window_started_at <= ? THEN ?
         ELSE client_login_attempts.window_started_at
       END,
       blocked_until = CASE
         WHEN client_login_attempts.blocked_until > ? THEN client_login_attempts.blocked_until
         WHEN (
           CASE
             WHEN client_login_attempts.window_started_at <= ? THEN 1
             ELSE client_login_attempts.attempts + 1
           END
         ) >= ? THEN ? + ?
         ELSE 0
       END,
       updated_at = ?
    `
  ).bind(
    attemptKey, now, now,
    now, now - windowSeconds,
    now, now - windowSeconds, now,
    now, now - windowSeconds, maxAttempts, now, windowSeconds,
    now
  ).run();
  }

  const row = await env.DB.prepare(
    `SELECT blocked_until FROM client_login_attempts
     WHERE attempt_key = ? LIMIT 1`
  ).bind(attemptKey).first<{ blocked_until: number }>();

  const blockedUntil = row?.blocked_until ?? 0;
  return {
    allowed: blockedUntil <= now,
    retryAfter: blockedUntil > now ? blockedUntil - now : 0,
  };
}

async function logAdminAction(
  env: Env,
  action: string,
  details: string
): Promise<void> {
  await env.DB.prepare(
    `INSERT INTO admin_logs (id, action, details, created_at)
     VALUES (?, ?, ?, ?)`
  )
    .bind(
      crypto.randomUUID(),
      action,
      details,
      Math.floor(Date.now() / 1000)
    )
    .run();
}

async function verifySession(
  request: Request,
  env: Env
): Promise<boolean> {
  const authorization = request.headers.get("Authorization");

  if (!authorization?.startsWith("Bearer ")) {
    return false;
  }

  const token = authorization.slice(7).trim();

  if (!/^[a-f0-9]{64}$/.test(token)) {
    return false;
  }

  const tokenHash = await sha256(token);
  const now = Math.floor(Date.now() / 1000);

  const session = await env.DB.prepare(
    `SELECT id FROM admin_sessions
     WHERE token_hash = ?
       AND revoked = 0
       AND expires_at > ?
     LIMIT 1`
  )
    .bind(tokenHash, now)
    .first();

  return session !== null;
}

async function verifyAdminAccess(
  request: Request,
  env: Env
): Promise<boolean> {
  // Seules les sessions administrateur valides sont acceptées.
  // Le secret permanent sert uniquement à ouvrir une session.
  return await verifySession(request, env);
}

async function requireAdmin(
  request: Request,
  env: Env
): Promise<Response | null> {
  if (!env.XXXCORE_ADMIN_SECRET) {
    return json({ error: "Admin secret not configured" }, 503);
  }

  try {
    if (!(await verifyAdminAccess(request, env))) {
      return json({ error: "Unauthorized" }, 403);
    }

    return null;
  } catch (error) {
    console.error("ADMIN_AUTH_ERROR:", error);
    return json({ error: "Authentication service unavailable" }, 503);
  }
}



/**
 * ZIVPN sync credentials are stored as AES-256-GCM ciphertext.
 * Format: v1.<base64-iv-12-bytes>.<base64-ciphertext-and-tag>.
 * The 32-byte encryption key is a Worker secret, never stored in D1 or Git.
 */
function decodeBase64(value: string): Uint8Array {
  const binary = atob(value);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

async function encryptZivpnPassword(
  password: string,
  encodedKey: string
): Promise<string> {
  const keyBytes = decodeBase64(encodedKey);
  if (keyBytes.length !== 32) throw new Error("Invalid ZIVPN AES-256 key");
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const key = await crypto.subtle.importKey(
    "raw", keyBytes, { name: "AES-GCM" }, false, ["encrypt"]
  );
  const encrypted = new Uint8Array(await crypto.subtle.encrypt(
    { name: "AES-GCM", iv, tagLength: 128 },
    key,
    new TextEncoder().encode(password)
  ));
  const toBase64 = (bytes: Uint8Array) =>
    btoa(Array.from(bytes, byte => String.fromCharCode(byte)).join(""));
  return `v1.${toBase64(iv)}.${toBase64(encrypted)}`;
}

async function decryptZivpnPassword(
  ciphertext: string,
  encodedKey: string
): Promise<string> {
  const parts = ciphertext.split(".");
  if (parts.length !== 3 || parts[0] !== "v1") {
    throw new Error("Unsupported ZIVPN ciphertext format");
  }

  const keyBytes = decodeBase64(encodedKey);
  const iv = decodeBase64(parts[1]);
  const encrypted = decodeBase64(parts[2]);
  if (keyBytes.length !== 32 || iv.length !== 12 || encrypted.length < 17) {
    throw new Error("Invalid ZIVPN encryption parameters");
  }

  const key = await crypto.subtle.importKey(
    "raw",
    keyBytes,
    { name: "AES-GCM" },
    false,
    ["decrypt"]
  );
  const clear = await crypto.subtle.decrypt(
    { name: "AES-GCM", iv, tagLength: 128 },
    key,
    encrypted
  );
  const password = new TextDecoder("utf-8", { fatal: true }).decode(clear);
  if (!password || password.length > 128 || /[\u0000-\u001F\u007F]/.test(password)) {
    throw new Error("Invalid decrypted ZIVPN password");
  }
  return password;
}

type ChatIdentity = { id: string; username: string; status: string };

async function authenticateChatUser(request: Request, env: Env): Promise<ChatIdentity | null> {
  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return null;
  const token = authorization.slice(7).trim();
  if (!/^[a-f0-9]{64}$/.test(token)) return null;
  const tokenHash = await sha256(token);
  const now = Math.floor(Date.now() / 1000);
  const row = await env.DB.prepare(
    `SELECT u.id, u.username, u.status
     FROM chat_sessions s JOIN chat_users u ON u.id = s.user_id
     WHERE s.token_hash = ? AND s.revoked = 0 AND s.expires_at > ? LIMIT 1`
  ).bind(tokenHash, now).first<ChatIdentity>();
  if (!row || row.status !== "active") return null;
  await env.DB.prepare("UPDATE chat_sessions SET last_seen_at = ? WHERE token_hash = ? AND revoked = 0").bind(now, tokenHash).run();
  await env.DB.prepare("UPDATE chat_users SET last_seen_at = ? WHERE id = ?").bind(now, row.id).run();
  return row;
}

function validChatMessage(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const message = value.trim();
  if (!message || message.length > 4000 || /[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]/.test(message)) return null;
  return message;
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);

    // ROOT - ADMIN PANEL
    if (
      request.method === "GET" &&
      url.pathname === "/"
    ) {
      return env.ASSETS.fetch(request);
    }

    // HEALTH
    if (request.method === "GET" && url.pathname === "/health") {
      try {
        await env.DB.prepare("SELECT 1").first();

        return json({
          status: "ok",
          database: "connected",
        });
      } catch (error) {
        console.error("HEALTH_CHECK_ERROR:", error);

        return json({
          status: "error",
          database: "unavailable",
        }, 503);
      }
    }
 
    // ZIVPN - PRIVATE D1-TO-ENGINE SYNCHRONIZATION API
    if (request.method === "GET" && url.pathname === "/internal/zivpn/sync") {
      const configuredToken = env.ZIVPN_SYNC_TOKEN;
      const authorization = request.headers.get("Authorization") || "";
      const suppliedToken = authorization.startsWith("Bearer ")
        ? authorization.slice(7).trim()
        : "";

      if (!configuredToken) {
        return json({ error: "ZIVPN sync is not configured" }, 503);
      }
      if (!suppliedToken || !constantTimeEqual(suppliedToken, configuredToken)) {
        return json({ error: "Unauthorized" }, 401);
      }
      if (!env.ZIVPN_SYNC_ENCRYPTION_KEY) {
        return json({ error: "ZIVPN credential decryption is not configured" }, 503);
      }

      try {
        const now = Math.floor(Date.now() / 1000);
        const rows = await env.DB.prepare(
          `SELECT username, password_ciphertext, expires_at,
                  quota_bytes, upload_bytes, download_bytes
           FROM zivpn_accounts
           WHERE status = 'active' AND expires_at > ?
           ORDER BY username COLLATE NOCASE`
        ).bind(now).all<{
          username: string;
          password_ciphertext: string | null;
          expires_at: number;
          quota_bytes: number;
          upload_bytes: number;
          download_bytes: number;
        }>();

        const accounts = rows.results || [];
        if (accounts.some(account => !account.password_ciphertext)) {
          return json({
            error: "One or more active ZIVPN accounts have no encrypted engine password",
          }, 503);
        }

        const credentials = await Promise.all(accounts.map(async account => ({
          username: account.username,
          password: await decryptZivpnPassword(
            account.password_ciphertext!,
            env.ZIVPN_SYNC_ENCRYPTION_KEY!
          ),
          expires_at: account.expires_at,
          quota_bytes: account.quota_bytes,
          upload_bytes: account.upload_bytes,
          download_bytes: account.download_bytes,
        })));

        return json({
          status: "ok",
          generated_at: now,
          count: credentials.length,
          accounts: credentials,
        });
      } catch (error) {
        console.error("ZIVPN_SYNC_ERROR:", error);
        return json({ error: "ZIVPN synchronization temporarily unavailable" }, 503);
      }
    }

    // XXX-CORE CHAT - INDEPENDENT USER ACCOUNTS
    if (request.method === "POST" && url.pathname === "/chat/register") {
      let body: { username?: unknown; password?: unknown };
      try { body = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
      const username = typeof body.username === "string" ? body.username.trim().toLowerCase() : "";
      const password = body.password;
      if (!/^[a-z0-9_.-]{3,32}$/.test(username)) return json({ error: "Nom d'utilisateur invalide (3 à 32 caractères)." }, 400);
      if (typeof password !== "string" || password.length < 10 || password.length > 128) return json({ error: "Le mot de passe doit contenir entre 10 et 128 caractères." }, 400);
      try {
        const rate = await checkIpRateLimit(env, request, "chat-register", 5, 3600);
        if (!rate.allowed) return json({ error: "Trop de créations de comptes. Réessaie plus tard.", retry_after: rate.retryAfter }, 429);
        const existing = await env.DB.prepare("SELECT id FROM chat_users WHERE username = ? COLLATE NOCASE LIMIT 1").bind(username).first();
        if (existing) return json({ error: "Ce nom d'utilisateur est déjà utilisé." }, 409);
        const id = crypto.randomUUID();
        const now = Math.floor(Date.now() / 1000);
        const passwordHash = await hashPassword(password);
        await env.DB.prepare("INSERT INTO chat_users (id, username, password_hash, status, created_at, updated_at, last_seen_at) VALUES (?, ?, ?, 'active', ?, ?, ?)").bind(id, username, passwordHash, now, now, now).run();
        return json({ status: "created", username, message: "Compte XXX-CORE Chat créé." }, 201);
      } catch (error) {
        console.error("CHAT_REGISTER_ERROR:", error);
        return json({ error: "Inscription Chat temporairement indisponible." }, 503);
      }
    }

    if (request.method === "POST" && url.pathname === "/chat/login") {
      let body: { username?: unknown; password?: unknown };
      try { body = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
      const username = typeof body.username === "string" ? body.username.trim().toLowerCase() : "";
      const password = body.password;
      if (!/^[a-z0-9_.-]{3,32}$/.test(username) || typeof password !== "string" || password.length > 128) return json({ error: "Identifiants invalides." }, 400);
      try {
        const rate = await checkIpRateLimit(env, request, "chat-login", 8, 900);
        if (!rate.allowed) return json({ error: "Trop de tentatives. Réessaie plus tard.", retry_after: rate.retryAfter }, 429);
        const user = await env.DB.prepare("SELECT id, username, password_hash, status FROM chat_users WHERE username = ? COLLATE NOCASE LIMIT 1").bind(username).first<{ id: string; username: string; password_hash: string; status: string }>();
        if (!user || user.status !== "active" || !(await verifyPassword(password, user.password_hash))) return json({ error: "Nom d'utilisateur ou mot de passe incorrect." }, 401);
        const token = randomToken();
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);
        const expiresAt = now + 30 * 24 * 60 * 60;
        await env.DB.prepare("INSERT INTO chat_sessions (id, user_id, token_hash, created_at, last_seen_at, expires_at, revoked) VALUES (?, ?, ?, ?, ?, ?, 0)").bind(crypto.randomUUID(), user.id, tokenHash, now, now, expiresAt).run();
        return json({ status: "authenticated", role: "chat_user", token, token_type: "Bearer", expires_at: expiresAt, user: { id: user.id, username: user.username } });
      } catch (error) {
        console.error("CHAT_LOGIN_ERROR:", error);
        return json({ error: "Connexion Chat temporairement indisponible." }, 503);
      }
    }

    if (request.method === "GET" && url.pathname === "/chat/me") {
      try {
        const user = await authenticateChatUser(request, env);
        if (!user) return json({ error: "Session Chat absente ou expirée." }, 401);
        return json({ status: "authenticated", role: "chat_user", user: { id: user.id, username: user.username } });
      } catch (error) {
        console.error("CHAT_SESSION_ERROR:", error);
        return json({ error: "Vérification Chat indisponible." }, 503);
      }
    }

    if (request.method === "GET" && url.pathname === "/chat/presence") {
      try {
        const user = await authenticateChatUser(request, env);
        if (!user) return json({ error: "Session Chat absente ou expirée." }, 401);
        const now = Math.floor(Date.now() / 1000);
        const [online, total] = await Promise.all([
          env.DB.prepare(
            "SELECT id, username FROM chat_users WHERE status = 'active' AND last_seen_at >= ? ORDER BY username LIMIT 200"
          ).bind(now - 90).all<{ id: string; username: string }>(),
          env.DB.prepare(
            "SELECT COUNT(*) AS count FROM chat_users WHERE status = 'active' AND last_seen_at >= ?" 
          ).bind(now - 90).first<{ count: number }>()
        ]);
        return json({
          status: "ok",
          current_user_id: user.id,
          online_users: online.results || [],
          online_count: total?.count || 0,
          checked_at: now
        });
      } catch (error) {
        console.error("CHAT_PRESENCE_ERROR:", error);
        return json({ error: "Présence Chat temporairement indisponible." }, 503);
      }
    }

    if (request.method === "POST" && url.pathname === "/chat/logout") {
      const authorization = request.headers.get("Authorization");
      if (!authorization?.startsWith("Bearer ")) return json({ error: "Session requise." }, 401);
      const token = authorization.slice(7).trim();
      if (!/^[a-f0-9]{64}$/.test(token)) return json({ error: "Session invalide." }, 401);
      try {
        await env.DB.prepare("UPDATE chat_sessions SET revoked = 1 WHERE token_hash = ? AND revoked = 0").bind(await sha256(token)).run();
        return json({ status: "logged_out" });
      } catch (error) {
        console.error("CHAT_LOGOUT_ERROR:", error);
        return json({ error: "Déconnexion Chat indisponible." }, 503);
      }
    }

    if (url.pathname.startsWith("/chat/")) {
      let user: ChatIdentity | null;
      try { user = await authenticateChatUser(request, env); }
      catch (error) { console.error("CHAT_AUTH_ERROR:", error); return json({ error: "Authentification Chat indisponible." }, 503); }
      if (!user) return json({ error: "Session Chat requise." }, 401);

      if (request.method === "GET" && url.pathname === "/chat/users") {
        const query = (url.searchParams.get("q") || "").trim().toLowerCase().replace(/[%_]/g, "").slice(0, 32);
        if (query.length < 2) return json({ users: [] });
        try {
          const result = await env.DB.prepare("SELECT id, username FROM chat_users WHERE status = 'active' AND id != ? AND username LIKE ? ORDER BY username LIMIT 30").bind(user.id, "%" + query + "%").all<{ id: string; username: string }>();
          return json({ users: result.results || [] });
        } catch (error) {
          console.error("CHAT_USER_SEARCH_ERROR:", error);
          return json({ error: "Recherche Chat indisponible." }, 503);
        }
      }

      if (request.method === "GET" && url.pathname === "/chat/conversations") {
        try {
          const now = Math.floor(Date.now() / 1000);
          await env.DB.prepare("INSERT OR IGNORE INTO chat_conversations (id, admin_user_id, created_at, updated_at, last_message_at) VALUES (?, ?, ?, ?, 0)").bind(crypto.randomUUID(), user.id, now, now).run();
          const result = await env.DB.prepare(
            `SELECT c.id, CASE WHEN c.admin_user_id IS NOT NULL THEN 'FRANKDEV' ELSE other.username END AS title,
                    CASE WHEN c.admin_user_id IS NOT NULL THEN 'admin' ELSE 'user' END AS conversation_type,
                    c.last_message_at,
                    (SELECT m.body FROM chat_messages m WHERE m.conversation_id = c.id ORDER BY m.created_at DESC, m.id DESC LIMIT 1) AS last_message,
                    (SELECT m.sender_role FROM chat_messages m WHERE m.conversation_id = c.id ORDER BY m.created_at DESC, m.id DESC LIMIT 1) AS last_sender_role
             FROM chat_conversations c
             LEFT JOIN chat_users other ON other.id = CASE WHEN c.user_a_id = ? THEN c.user_b_id ELSE c.user_a_id END
             WHERE c.admin_user_id = ? OR c.user_a_id = ? OR c.user_b_id = ?
             ORDER BY c.last_message_at DESC, c.created_at DESC LIMIT 100`
          ).bind(user.id, user.id, user.id, user.id).all();
          return json({ conversations: result.results || [] });
        } catch (error) {
          console.error("CHAT_CONVERSATIONS_ERROR:", error);
          return json({ error: "Chargement des conversations impossible." }, 503);
        }
      }

      if (request.method === "POST" && url.pathname === "/chat/conversations") {
        let body: { username?: unknown };
        try { body = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
        const targetName = typeof body.username === "string" ? body.username.trim().toLowerCase() : "";
        if (!/^[a-z0-9_.-]{3,32}$/.test(targetName)) return json({ error: "Destinataire invalide." }, 400);
        try {
          const target = await env.DB.prepare("SELECT id, username FROM chat_users WHERE username = ? COLLATE NOCASE AND status = 'active' LIMIT 1").bind(targetName).first<{ id: string; username: string }>();
          if (!target) return json({ error: "Utilisateur introuvable." }, 404);
          if (target.id === user.id) return json({ error: "Tu ne peux pas ouvrir une conversation avec toi-même." }, 400);
          const [a, b] = [user.id, target.id].sort();
          const existing = await env.DB.prepare("SELECT id FROM chat_conversations WHERE user_a_id = ? AND user_b_id = ? LIMIT 1").bind(a, b).first<{ id: string }>();
          const id = existing?.id || crypto.randomUUID();
          if (!existing) {
            const now = Math.floor(Date.now() / 1000);
            await env.DB.prepare("INSERT OR IGNORE INTO chat_conversations (id, user_a_id, user_b_id, created_at, updated_at, last_message_at) VALUES (?, ?, ?, ?, ?, 0)").bind(id, a, b, now, now).run();
          }
          return json({ status: "ready", conversation_id: id, username: target.username });
        } catch (error) {
          console.error("CHAT_CREATE_CONVERSATION_ERROR:", error);
          return json({ error: "Création de conversation impossible." }, 503);
        }
      }

      if (request.method === "GET" && url.pathname === "/chat/messages") {
        const conversationId = url.searchParams.get("conversation_id") || "";
        if (!/^[0-9a-f-]{36}$/i.test(conversationId)) return json({ error: "Conversation invalide." }, 400);
        try {
          const conversation = await env.DB.prepare("SELECT id FROM chat_conversations WHERE id = ? AND (admin_user_id = ? OR user_a_id = ? OR user_b_id = ?) LIMIT 1").bind(conversationId, user.id, user.id, user.id).first();
          if (!conversation) return json({ error: "Conversation introuvable." }, 404);
          const result = await env.DB.prepare("SELECT id, sender_role, sender_username, body, created_at FROM chat_messages WHERE conversation_id = ? ORDER BY created_at DESC, id DESC LIMIT 50").bind(conversationId).all();
          return json({ messages: (result.results || []).reverse() });
        } catch (error) {
          console.error("CHAT_MESSAGES_ERROR:", error);
          return json({ error: "Chargement des messages impossible." }, 503);
        }
      }

      if (request.method === "POST" && url.pathname === "/chat/messages") {
        let body: { conversation_id?: unknown; message?: unknown };
        try { body = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
        const conversationId = typeof body.conversation_id === "string" ? body.conversation_id : "";
        const message = validChatMessage(body.message);
        if (!/^[0-9a-f-]{36}$/i.test(conversationId) || !message) return json({ error: "Message invalide (4 000 caractères maximum)." }, 400);
        try {
          const rate = await checkIpRateLimit(env, request, "chat-send", 30, 60);
          if (!rate.allowed) return json({ error: "Envoi trop rapide. Patiente un instant.", retry_after: rate.retryAfter }, 429);
          const conversation = await env.DB.prepare("SELECT id FROM chat_conversations WHERE id = ? AND (admin_user_id = ? OR user_a_id = ? OR user_b_id = ?) LIMIT 1").bind(conversationId, user.id, user.id, user.id).first();
          if (!conversation) return json({ error: "Conversation introuvable." }, 404);
          const now = Math.floor(Date.now() / 1000);
          const messageId = crypto.randomUUID();
          await env.DB.prepare("INSERT INTO chat_messages (id, conversation_id, sender_role, sender_user_id, sender_username, body, created_at) VALUES (?, ?, 'user', ?, ?, ?, ?)").bind(messageId, conversationId, user.id, user.username, message, now).run();
          await env.DB.prepare("UPDATE chat_conversations SET updated_at = ?, last_message_at = ? WHERE id = ?").bind(now, now, conversationId).run();
          return json({ status: "sent", message: { id: messageId, sender_role: "user", sender_username: user.username, body: message, created_at: now } }, 201);
        } catch (error) {
          console.error("CHAT_SEND_ERROR:", error);
          return json({ error: "Envoi du message impossible." }, 503);
        }
      }
      return json({ error: "Route Chat introuvable." }, 404);
    }

    // XXX-CORE CHAT - ADMIN INBOX (admin session only)
    if (url.pathname.startsWith("/admin/chat/")) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      if (request.method === "GET" && url.pathname === "/admin/chat/inbox") {
        try {
          const result = await env.DB.prepare(
            `SELECT c.id AS conversation_id, u.username, c.last_message_at,
                    (SELECT m.body FROM chat_messages m WHERE m.conversation_id = c.id ORDER BY m.created_at DESC, m.id DESC LIMIT 1) AS last_message
             FROM chat_conversations c JOIN chat_users u ON u.id = c.admin_user_id
             WHERE c.admin_user_id IS NOT NULL ORDER BY c.last_message_at DESC, c.created_at DESC LIMIT 200`
          ).all();
          return json({ conversations: result.results || [] });
        } catch (error) {
          console.error("ADMIN_CHAT_INBOX_ERROR:", error);
          return json({ error: "Boîte Chat indisponible." }, 503);
        }
      }
      if (request.method === "GET" && url.pathname === "/admin/chat/messages") {
        const conversationId = url.searchParams.get("conversation_id") || "";
        if (!/^[0-9a-f-]{36}$/i.test(conversationId)) return json({ error: "Conversation invalide." }, 400);
        try {
          const exists = await env.DB.prepare("SELECT id FROM chat_conversations WHERE id = ? AND admin_user_id IS NOT NULL LIMIT 1").bind(conversationId).first();
          if (!exists) return json({ error: "Conversation introuvable." }, 404);
          const result = await env.DB.prepare("SELECT id, sender_role, sender_username, body, created_at FROM chat_messages WHERE conversation_id = ? ORDER BY created_at DESC, id DESC LIMIT 50").bind(conversationId).all();
          return json({ messages: (result.results || []).reverse() });
        } catch (error) {
          console.error("ADMIN_CHAT_MESSAGES_ERROR:", error);
          return json({ error: "Messages indisponibles." }, 503);
        }
      }
      if (request.method === "POST" && url.pathname === "/admin/chat/messages") {
        let body: { conversation_id?: unknown; message?: unknown };
        try { body = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
        const conversationId = typeof body.conversation_id === "string" ? body.conversation_id : "";
        const message = validChatMessage(body.message);
        if (!/^[0-9a-f-]{36}$/i.test(conversationId) || !message) return json({ error: "Message invalide." }, 400);
        try {
          const exists = await env.DB.prepare("SELECT id FROM chat_conversations WHERE id = ? AND admin_user_id IS NOT NULL LIMIT 1").bind(conversationId).first();
          if (!exists) return json({ error: "Conversation introuvable." }, 404);
          const now = Math.floor(Date.now() / 1000);
          const messageId = crypto.randomUUID();
          await env.DB.prepare("INSERT INTO chat_messages (id, conversation_id, sender_role, sender_user_id, sender_username, body, created_at) VALUES (?, ?, 'admin', NULL, 'FRANKDEV', ?, ?)").bind(messageId, conversationId, message, now).run();
          await env.DB.prepare("UPDATE chat_conversations SET updated_at = ?, last_message_at = ? WHERE id = ?").bind(now, now, conversationId).run();
          return json({ status: "sent", message: { id: messageId, sender_role: "admin", sender_username: "FRANKDEV", body: message, created_at: now } }, 201);
        } catch (error) {
          console.error("ADMIN_CHAT_SEND_ERROR:", error);
          return json({ error: "Envoi du message impossible." }, 503);
        }
      }
      return json({ error: "Route Chat introuvable." }, 404);
    }

    // CLIENT REGISTRATION - MANUAL ADMIN APPROVAL
if (
  request.method === "POST" &&
  url.pathname === "/client/register"
) {
  try {
    const limit = await checkIpRateLimit(env, request, "client-register", 6, 3600);
    if (!limit.allowed) {
      return json({
        error: "Trop de demandes d'inscription depuis cette connexion.",
        retry_after: limit.retryAfter,
      }, 429);
    }
  } catch (error) {
    console.error("CLIENT_REGISTRATION_RATE_LIMIT_ERROR:", error);
    return json({ error: "Service d'inscription temporairement indisponible." }, 503);
  }

  let body: {
    username?: unknown;
    password?: unknown;
  };

  try {
    body = await request.json();
  } catch {
    return json({ error: "Invalid JSON" }, 400);
  }

  const username =
    typeof body.username === "string"
      ? body.username.trim().toLowerCase()
      : "";

  const password = body.password;

  if (!/^[a-z0-9_.-]{3,32}$/.test(username)) {
    return json({ error: "Nom d'utilisateur invalide" }, 400);
  }

  if (
    typeof password !== "string" ||
    password.length < 10 ||
    password.length > 128
  ) {
    return json({
      error: "Le mot de passe doit contenir entre 10 et 128 caractères",
    }, 400);
  }

  try {
    const existingClient = await env.DB.prepare(
      `SELECT id FROM clients
       WHERE lower(username) = ?
       LIMIT 1`
    )
      .bind(username)
      .first();

    if (existingClient) {
      return json({
        error: "Ce nom d'utilisateur est déjà utilisé",
      }, 409);
    }

    const existingRequest = await env.DB.prepare(
      `SELECT id FROM client_registration_requests
       WHERE lower(username) = ?
         AND status = 'pending'
       LIMIT 1`
    )
      .bind(username)
      .first();

    if (existingRequest) {
      return json({
        error: "Une demande d'inscription est déjà en attente",
      }, 409);
    }

    const id = crypto.randomUUID();
    const passwordHash = await hashPassword(password);
    const now = Math.floor(Date.now() / 1000);

    await env.DB.prepare(
      `INSERT INTO client_registration_requests (
        id, username, password_hash, status, created_at
      )
      VALUES (?, ?, ?, 'pending', ?)`
    )
      .bind(id, username, passwordHash, now)
      .run();

    return json({
      status: "pending",
      message: "Votre demande a été envoyée. Elle attend l'approbation de l'administrateur.",
    }, 201);

  } catch (error) {
    console.error("CLIENT_REGISTRATION_ERROR:", error);

    return json({
      error: "Impossible d'enregistrer la demande",
    }, 500);
  }
}

    // FREE VPN TELEMETRY - independent from paid client subscriptions
    if (request.method === "POST" && url.pathname === "/client/free-vpn-event") {
      let body: { event?: string; profile_id?: string; session_id?: string; profile_name?: string; username?: string; server_address?: string; protocol?: string; };
      try { body = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
      const { event, profile_id: profileId, session_id: sessionId } = body;
      const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
      if ((event !== "connected" && event !== "disconnected") || typeof profileId !== "string" || !uuidPattern.test(profileId) || typeof sessionId !== "string" || !uuidPattern.test(sessionId)) return json({ error: "Invalid free VPN event" }, 400);
      const now = Math.floor(Date.now() / 1000);
      try {
        const ip = request.headers.get("CF-Connecting-IP") || "unknown";
        const ipHash = await sha256("free-vpn-event:" + ip);
        await env.DB.prepare(
          `INSERT INTO free_vpn_event_limits (ip_hash, window_started_at, event_count, updated_at)
           VALUES (?, ?, 1, ?)
           ON CONFLICT(ip_hash) DO UPDATE SET
             event_count = CASE WHEN free_vpn_event_limits.window_started_at <= ? THEN 1 ELSE free_vpn_event_limits.event_count + 1 END,
             window_started_at = CASE WHEN free_vpn_event_limits.window_started_at <= ? THEN excluded.window_started_at ELSE free_vpn_event_limits.window_started_at END,
             updated_at = excluded.updated_at`
        ).bind(ipHash, now, now, now - 60, now - 60).run();
        const rate = await env.DB.prepare("SELECT event_count FROM free_vpn_event_limits WHERE ip_hash = ? LIMIT 1").bind(ipHash).first<{ event_count: number }>();
        if ((rate?.event_count || 0) > 60) return json({ error: "Too many telemetry events" }, 429);
        if (event === "connected") {
          const profileName = typeof body.profile_name === "string" ? body.profile_name.trim().slice(0, 80) : "";
          const username = typeof body.username === "string" ? body.username.trim().slice(0, 64) : null;
          const serverAddress = typeof body.server_address === "string" ? body.server_address.trim().slice(0, 255) : "";
          const protocol = typeof body.protocol === "string" ? body.protocol.trim().toLowerCase().slice(0, 32) : "";
          if (!profileName || !serverAddress || !/^[a-z0-9_-]{2,32}$/.test(protocol) || /[\r\n\u0000-\u001f]/.test(profileName + serverAddress + (username || ""))) return json({ error: "Incomplete free VPN profile" }, 400);
          const result = await env.DB.prepare(
            `INSERT INTO free_vpn_sessions (session_id, profile_id, profile_name, username, server_address, protocol, status, connected_at, last_seen_at, disconnected_at)
             VALUES (?, ?, ?, ?, ?, ?, 'connected', ?, ?, NULL)
             ON CONFLICT(session_id) DO UPDATE SET profile_name=excluded.profile_name, username=excluded.username, server_address=excluded.server_address, protocol=excluded.protocol, status='connected', last_seen_at=excluded.last_seen_at, disconnected_at=NULL
             WHERE free_vpn_sessions.profile_id = excluded.profile_id`
          ).bind(sessionId, profileId, profileName, username || null, serverAddress, protocol, now, now).run();
          if (result.meta.changes === 0) return json({ error: "Free VPN session identifier conflict" }, 409);
          return json({ status: "recorded", access_mode: "FREE", event, timestamp: now });
        }
        await env.DB.prepare(
          `UPDATE free_vpn_sessions SET status='disconnected', last_seen_at=?, disconnected_at=? WHERE session_id=? AND profile_id=? AND status='connected'`
        ).bind(now, now, sessionId, profileId).run();
        return json({ status: "recorded", access_mode: "FREE", event, timestamp: now });
      } catch (error) {
        console.error("FREE_VPN_EVENT_ERROR:", error);
        return json({ error: "Unable to record free VPN event" }, 500);
      }
    }

    // CLIENT LOGIN - ANDROID AUTHENTICATION
    if (
      request.method === "POST" &&
      url.pathname === "/client/login"
    ) {
      let body: {
        username?: string;
        password?: string;
      };

      try {
        body = await request.json();
      } catch {
        return json({ error: "Invalid JSON" }, 400);
      }

      const username = body.username?.trim().toLowerCase();
      const password = body.password;

      if (
        !username ||
        !/^[a-z0-9_.-]{3,32}$/.test(username) ||
        typeof password !== "string" ||
        password.length < 1 ||
        password.length > 128
      ) {
        return json({ error: "Invalid credentials" }, 400);
      }

      const now = Math.floor(Date.now() / 1000);
      const ip = request.headers.get("CF-Connecting-IP") || "unknown";
      const attemptKey = await sha256(
        `client-login:${username}:${ip}`
      );

      try {
        // CHECK LOGIN RATE LIMIT
        const attempt = await env.DB.prepare(
          `SELECT attempts, window_started_at, blocked_until
           FROM client_login_attempts
           WHERE attempt_key = ?
           LIMIT 1`
        )
          .bind(attemptKey)
          .first<{
            attempts: number;
            window_started_at: number;
            blocked_until: number;
          }>();

        if (attempt && attempt.blocked_until > now) {
          return json({
            error: "Too many login attempts",
            message: "Please try again later",
            retry_after: attempt.blocked_until,
          }, 429);
        }

        // FIND CLIENT
        const client = await env.DB.prepare(
          `SELECT id, username, password_hash, active
           FROM clients
           WHERE username = ?
           LIMIT 1`
        )
          .bind(username)
          .first<{
            id: string;
            username: string;
            password_hash: string;
            active: number;
          }>();

        // VERIFY PASSWORD
        const passwordValid = client
          ? await verifyPassword(password, client.password_hash)
          : false;

        if (!client || !passwordValid) {
          const resetWindow =
            !attempt || now - attempt.window_started_at >= 900;

          const nextAttempts = resetWindow
            ? 1
            : attempt.attempts + 1;

          const windowStartedAt = resetWindow
            ? now
            : attempt.window_started_at;

          const blockedUntil = nextAttempts >= 5
            ? now + 900
            : 0;

          await env.DB.prepare(
            `INSERT INTO client_login_attempts (
               attempt_key,
               attempts,
               window_started_at,
               blocked_until,
               updated_at
             )
             VALUES (?, ?, ?, ?, ?)
             ON CONFLICT(attempt_key) DO UPDATE SET
               attempts = excluded.attempts,
               window_started_at = excluded.window_started_at,
               blocked_until = excluded.blocked_until,
               updated_at = excluded.updated_at`
          )
            .bind(
              attemptKey,
              nextAttempts,
              windowStartedAt,
              blockedUntil,
              now
            )
            .run();

          return json({
            error: "Invalid username or password",
          }, 401);
        }

        // CLEAR FAILED ATTEMPTS AFTER VALID PASSWORD
        await env.DB.prepare(
          `DELETE FROM client_login_attempts
           WHERE attempt_key = ?`
        )
          .bind(attemptKey)
          .run();

        // CHECK CLIENT STATUS
        if (client.active !== 1) {
          return json({
            error: "Client account is disabled",
          }, 403);
        }

        // CHECK ACTIVE SUBSCRIPTION AND VALID DATES
        const subscription = await env.DB.prepare(
          `SELECT
             id,
             plan_name,
             starts_at,
             expires_at,
             quota_bytes
           FROM client_subscriptions
           WHERE client_id = ?
             AND status = 'active'
             AND starts_at <= ?
             AND expires_at > ?
           ORDER BY created_at DESC
           LIMIT 1`
        )
          .bind(client.id, now, now)
          .first<{
            id: string;
            plan_name: string;
            starts_at: number;
            expires_at: number;
            quota_bytes: number;
          }>();

        if (!subscription) {
          return json({
            error: "Subscription unavailable",
            message: "Your subscription is expired, suspended, cancelled or not yet active",
          }, 403);
        }

        // REPLACE ANY PREVIOUS CLIENT SESSION AFTER A FRESH PASSWORD AUTHENTICATION.
        // This keeps the one-device policy while allowing the owner to sign in again.
        const token = randomToken();
        const tokenHash = await sha256(token);
        const sessionId = crypto.randomUUID();
        const expiresAt = now + (30 * 24 * 60 * 60);

        try {
          // Revoke the old VPN tunnel session and authentication session before
          // inserting the new one. D1 batch keeps the single-active-session
          // invariant enforced by idx_one_active_auth_session_per_client.
          await env.DB.batch([
            env.DB.prepare(
              `UPDATE client_sessions
               SET revoked = 1,
                   disconnected_at = ?
               WHERE client_id = ?
                 AND revoked = 0`
            ).bind(now, client.id),
            env.DB.prepare(
              `UPDATE client_auth_sessions
               SET revoked = 1
               WHERE client_id = ? AND revoked = 0`
            ).bind(client.id),
            env.DB.prepare(
              `INSERT INTO client_auth_sessions (
                 id, client_id, token_hash, created_at,
                 last_seen_at, expires_at, revoked
               ) VALUES (?, ?, ?, ?, ?, ?, 0)`
            ).bind(sessionId, client.id, tokenHash, now, now, expiresAt)
          ]);
        } catch (sessionError) {
          console.error("CLIENT_SESSION_REPLACEMENT_ERROR:", sessionError);
          throw sessionError;
        }

        return json({
          status: "authenticated",
          role: "client",
          token,
          token_type: "Bearer",
          expires_at: expiresAt,
          client: {
            id: client.id,
            username: client.username,
          },
          subscription: {
            id: subscription.id,
            plan_name: subscription.plan_name,
            starts_at: subscription.starts_at,
            expires_at: subscription.expires_at,
            quota_bytes: subscription.quota_bytes,
          },
        });

      } catch (error) {
        console.error("CLIENT_LOGIN_ERROR:", error);

        return json({
          error: "Client login failed",
        }, 500);
      }
    }

    // CLIENT SESSION VERIFICATION - ANDROID
    if (
      request.method === "POST" &&
      url.pathname === "/client/me"
    ) {
      const authorization = request.headers.get("Authorization");

      if (!authorization?.startsWith("Bearer ")) {
        return json({
          error: "Authentication required",
        }, 401);
      }

      const token = authorization.slice(7).trim();

      if (!/^[a-f0-9]{64}$/.test(token)) {
        return json({
          error: "Invalid authentication token",
        }, 401);
      }

      try {
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);

        // FIND CLIENT SESSION
        const session = await env.DB.prepare(
          `SELECT
             s.id AS session_id,
             s.client_id,
             s.expires_at,
             s.revoked,
             c.username,
             c.active
           FROM client_auth_sessions s
           INNER JOIN clients c ON c.id = s.client_id
           WHERE s.token_hash = ?
           LIMIT 1`
        )
          .bind(tokenHash)
          .first<{
            session_id: string;
            client_id: string;
            expires_at: number;
            revoked: number;
            username: string;
            active: number;
          }>();

        if (
          !session ||
          session.revoked !== 0 ||
          session.expires_at <= now
        ) {
          return json({
            error: "Session expired or invalid",
          }, 401);
        }

        // CHECK CLIENT ACCOUNT
        if (session.active !== 1) {
          await env.DB.prepare(
            `UPDATE client_auth_sessions
             SET revoked = 1
             WHERE id = ?`
          )
            .bind(session.session_id)
            .run();

          return json({
            error: "Client account is disabled",
          }, 403);
        }

        // CHECK ACTIVE SUBSCRIPTION
        const subscription = await env.DB.prepare(
          `SELECT
             id,
             plan_name,
             starts_at,
             expires_at,
             quota_bytes
           FROM client_subscriptions
           WHERE client_id = ?
             AND status = 'active'
             AND starts_at <= ?
             AND expires_at > ?
           ORDER BY created_at DESC
           LIMIT 1`
        )
          .bind(session.client_id, now, now)
          .first<{
            id: string;
            plan_name: string;
            starts_at: number;
            expires_at: number;
            quota_bytes: number;
          }>();

        if (!subscription) {
          await env.DB.prepare(
            `UPDATE client_auth_sessions
             SET revoked = 1
             WHERE id = ?`
          )
            .bind(session.session_id)
            .run();

          return json({
            error: "Subscription unavailable",
          }, 403);
        }

        // UPDATE SESSION ACTIVITY
        await env.DB.prepare(
          `UPDATE client_auth_sessions
           SET last_seen_at = ?
           WHERE id = ?
             AND revoked = 0`
        )
          .bind(now, session.session_id)
          .run();

        return json({
          status: "authenticated",
          role: "client",
          client: {
            id: session.client_id,
            username: session.username,
          },
          subscription: {
            id: subscription.id,
            plan_name: subscription.plan_name,
            starts_at: subscription.starts_at,
            expires_at: subscription.expires_at,
            quota_bytes: subscription.quota_bytes,
          },
          session: {
            expires_at: session.expires_at,
          },
        });

      } catch (error) {
        console.error("CLIENT_SESSION_ERROR:", error);

        return json({
          error: "Unable to verify client session",
        }, 500);
      }
    }
    // Public ZIVPN catalogue: display metadata only, never UDP credentials.
    if (request.method === "GET" && url.pathname === "/public/zivpn/servers") {
      try {
        const now = Math.floor(Date.now() / 1000);
        const result = await env.DB.prepare(
          "SELECT id, provider, host, udp_port, udp_port_range, country_code, country_name, display_name, access_level, expires_at FROM zivpn_servers WHERE status = 'active' AND expires_at > ? ORDER BY provider COLLATE NOCASE, host COLLATE NOCASE"
        ).bind(now).all<{
          id: string; provider: string; host: string; udp_port: number;
          udp_port_range: string | null; country_code: string; country_name: string;
          display_name: string; access_level: string; expires_at: number;
        }>();
        const servers = (result.results || []).map(server => ({
          id: server.id, provider: server.provider,
          country_code: server.country_code, country_name: server.country_name,
          display_name: server.display_name, access_level: server.access_level,
          expires_at: server.expires_at,
        }));
        return json({ status: "ok", generated_at: now, count: servers.length, servers });
      } catch (error) {
        console.error("PUBLIC_ZIVPN_CATALOG_ERROR:", error);
        return json({ error: "Catalogue ZIVPN indisponible." }, 503);
      }
    }

    // FREE servers can be connected to without an account. PREMIUM credentials
    // are released only after validating a live non-FREE subscription.
    if (request.method === "POST" && url.pathname === "/public/zivpn/connect") {
      if (!env.ZIVPN_SYNC_ENCRYPTION_KEY) return json({ error: "Service de connexion ZIVPN non configuré." }, 503);
      let body: { server_id?: unknown };
      try { body = await request.json(); } catch { return json({ error: "JSON invalide." }, 400); }
      const serverId = typeof body.server_id === "string" ? body.server_id.trim() : "";
      if (!/^[0-9a-f-]{36}$/i.test(serverId)) return json({ error: "Identifiant de serveur invalide." }, 400);
      try {
        const now = Math.floor(Date.now() / 1000);
        const server = await env.DB.prepare(
          "SELECT id, provider, host, udp_port, udp_port_range, udp_password_ciphertext, country_code, country_name, display_name, access_level, expires_at FROM zivpn_servers WHERE id = ? AND status = 'active' AND expires_at > ? LIMIT 1"
        ).bind(serverId, now).first<{
          id: string; provider: string; host: string; udp_port: number; udp_port_range: string | null;
          udp_password_ciphertext: string; country_code: string; country_name: string;
          display_name: string; access_level: string; expires_at: number;
        }>();
        if (!server) return json({ error: "Serveur indisponible ou expiré." }, 404);

        let premiumAllowed = false;
        const authorization = request.headers.get("Authorization");
        if (authorization?.startsWith("Bearer ")) {
          const token = authorization.slice(7).trim();
          if (/^[a-f0-9]{64}$/.test(token)) {
            const tokenHash = await sha256(token);
            const session = await env.DB.prepare(
              "SELECT s.id AS session_id, s.client_id, s.expires_at, s.revoked, c.active FROM client_auth_sessions s INNER JOIN clients c ON c.id = s.client_id WHERE s.token_hash = ? LIMIT 1"
            ).bind(tokenHash).first<{ session_id: string; client_id: string; expires_at: number; revoked: number; active: number }>();
            if (session && session.revoked === 0 && session.expires_at > now && session.active === 1) {
              const subscription = await env.DB.prepare(
                "SELECT plan_name FROM client_subscriptions WHERE client_id = ? AND status = 'active' AND starts_at <= ? AND expires_at > ? ORDER BY created_at DESC LIMIT 1"
              ).bind(session.client_id, now, now).first<{ plan_name: string }>();
              premiumAllowed = !!subscription && /(^|[^a-z])(premium|pro|vip)([^a-z]|$)/i.test(subscription.plan_name || "");
            }
          }
        }

        if (server.access_level === "PREMIUM" && !premiumAllowed) {
          return json({ error: "Ce serveur est réservé aux abonnés PREMIUM. Connecte-toi avec un abonnement actif." }, 403);
        }
        const password = await decryptZivpnPassword(server.udp_password_ciphertext, env.ZIVPN_SYNC_ENCRYPTION_KEY);
        return json({ status: "ok", server: {
          id: server.id, provider: server.provider, host: server.host,
          port: server.udp_port, port_range: server.udp_port_range || String(server.udp_port),
          country_code: server.country_code, country_name: server.country_name,
          display_name: server.display_name, access_level: server.access_level,
          expires_at: server.expires_at, password,
        } });
      } catch (error) {
        console.error("PUBLIC_ZIVPN_CONNECT_ERROR:", error);
        return json({ error: "Impossible de préparer la connexion ZIVPN." }, 503);
      }
    }

    // AUTHENTICATED ZIVPN SERVER CATALOG FOR ANDROID CLIENTS
    if (
      request.method === "POST" &&
      url.pathname === "/client/zivpn/servers"
    ) {
      const authorization = request.headers.get("Authorization");
      if (!authorization?.startsWith("Bearer ")) {
        return json({ error: "Authentication required" }, 401);
      }
      const token = authorization.slice(7).trim();
      if (!/^[a-f0-9]{64}$/.test(token)) {
        return json({ error: "Invalid authentication token" }, 401);
      }
      if (!env.ZIVPN_SYNC_ENCRYPTION_KEY) {
        return json({ error: "ZIVPN credential service is not configured" }, 503);
      }

      try {
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);
        const session = await env.DB.prepare(
          `SELECT s.id AS session_id, s.client_id, s.expires_at, s.revoked,
                  c.username, c.active
           FROM client_auth_sessions s
           INNER JOIN clients c ON c.id = s.client_id
           WHERE s.token_hash = ? LIMIT 1`
        ).bind(tokenHash).first<{
          session_id: string;
          client_id: string;
          expires_at: number;
          revoked: number;
          username: string;
          active: number;
        }>();

        if (!session || session.revoked !== 0 || session.expires_at <= now) {
          return json({ error: "Session expired or invalid" }, 401);
        }
        if (session.active !== 1) {
          await env.DB.prepare(
            "UPDATE client_auth_sessions SET revoked = 1 WHERE id = ?"
          ).bind(session.session_id).run();
          return json({ error: "Client account is disabled" }, 403);
        }

        const subscription = await env.DB.prepare(
          `SELECT id, plan_name FROM client_subscriptions
           WHERE client_id = ? AND status = 'active'
             AND starts_at <= ? AND expires_at > ?
           ORDER BY created_at DESC LIMIT 1`
        ).bind(session.client_id, now, now).first<{ id: string; plan_name: string }>();

        if (!subscription) {
          await env.DB.prepare(
            "UPDATE client_auth_sessions SET revoked = 1 WHERE id = ?"
          ).bind(session.session_id).run();
          return json({ error: "Subscription unavailable" }, 403);
        }

        const rows = await env.DB.prepare(
          "SELECT id, provider, host, udp_port, udp_port_range, country_code, country_name, display_name, access_level, expires_at FROM zivpn_servers WHERE status = 'active' AND expires_at > ? AND (? = 1 OR access_level = 'FREE') ORDER BY provider COLLATE NOCASE, host COLLATE NOCASE"
        ).bind(now, (typeof subscription.plan_name === "string" && /(^|[^a-z])(premium|pro|vip)([^a-z]|$)/i.test(subscription.plan_name)) ? 1 : 0).all<{
          id: string; provider: string; host: string; udp_port: number; udp_port_range: string | null;
          country_code: string; country_name: string; display_name: string; access_level: string; expires_at: number;
        }>();

        const servers = (rows.results || []).map(server => ({
          id: server.id, provider: server.provider,
          country_code: server.country_code, country_name: server.country_name,
          display_name: server.display_name, access_level: server.access_level,
          expires_at: server.expires_at,
        }));

        await env.DB.prepare(
          "UPDATE client_auth_sessions SET last_seen_at = ? WHERE id = ? AND revoked = 0"
        ).bind(now, session.session_id).run();

        return json({
          status: "ok",
          generated_at: now,
          count: servers.length,
          servers,
        });
      } catch (error) {
        console.error("CLIENT_ZIVPN_SERVERS_ERROR:", error);
        return json({ error: "Unable to load ZIVPN servers" }, 503);
      }
    }

    // Client-reported ZIVUDP traffic. Totals represent XXX-CORE VPN clients only.
    if (request.method === "POST" && url.pathname === "/client/zivpn/traffic") {
      let body: { server_id?: unknown; device_id?: unknown; session_id?: unknown; upload_bytes?: unknown; download_bytes?: unknown };
      try { body = await request.json(); } catch { return json({ error: "Invalid JSON" }, 400); }
      const serverId = typeof body.server_id === "string" ? body.server_id.trim() : "";
      const deviceId = typeof body.device_id === "string" ? body.device_id.trim() : "";
      const sessionId = typeof body.session_id === "string" ? body.session_id.trim() : "";
      const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
      if (!uuid.test(serverId) || !uuid.test(deviceId) || !uuid.test(sessionId)) return json({ error: "Invalid identifiers" }, 400);
      if (!Number.isSafeInteger(body.upload_bytes) || (body.upload_bytes as number) < 0 || !Number.isSafeInteger(body.download_bytes) || (body.download_bytes as number) < 0) return json({ error: "Invalid counters" }, 400);
      try {
        const rate = await checkIpRateLimit(env, request, "zivpn-traffic", 120, 60);
        if (!rate.allowed) return json({ error: "Rate limit exceeded", retry_after: rate.retryAfter }, 429);
        const now = Math.floor(Date.now() / 1000);
        const server = await env.DB.prepare("SELECT id, access_level FROM zivpn_servers WHERE id = ? AND status = 'active' AND expires_at > ? LIMIT 1").bind(serverId, now).first();
        if (!server) return json({ error: "ZIVUDP server unavailable" }, 404);
        // Metrics are accepted only from a signed-in XXX-CORE account.
        // Public FREE guest access remains available for connection, but guest
        // reports are deliberately excluded because they can be forged anonymously.
        const authorization = request.headers.get("Authorization") || "";
        const token = authorization.startsWith("Bearer ") ? authorization.slice(7).trim() : "";
        if (!/^[a-f0-9]{64}$/.test(token)) return json({ error: "Client authentication required for traffic reporting" }, 401);
        const tokenHash = await sha256(token);
        const clientSession = await env.DB.prepare(
          "SELECT s.id AS session_id, s.client_id, s.expires_at, s.revoked, c.active FROM client_auth_sessions s INNER JOIN clients c ON c.id = s.client_id WHERE s.token_hash = ? LIMIT 1"
        ).bind(tokenHash).first<{ session_id: string; client_id: string; expires_at: number; revoked: number; active: number }>();
        if (!clientSession || clientSession.revoked !== 0 || clientSession.expires_at <= now || clientSession.active !== 1) {
          return json({ error: "Invalid client session" }, 401);
        }
        if (server.access_level === "PREMIUM") {
          const subscription = await env.DB.prepare(
            "SELECT plan_name FROM client_subscriptions WHERE client_id = ? AND status = 'active' AND starts_at <= ? AND expires_at > ? ORDER BY created_at DESC LIMIT 1"
          ).bind(clientSession.client_id, now, now).first<{ plan_name: string }>();
          if (!subscription || !/(^|[^a-z])(premium|pro|vip)([^a-z]|$)/i.test(subscription.plan_name || "")) {
            return json({ error: "Premium subscription required" }, 403);
          }
        }
        await env.DB.prepare("UPDATE client_auth_sessions SET last_seen_at = ? WHERE id = ? AND revoked = 0")
          .bind(now, clientSession.session_id).run();
        await env.DB.prepare("INSERT INTO zivpn_traffic_sessions (server_id, device_id, session_id, upload_bytes, download_bytes, last_seen_at) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT(server_id, device_id, session_id) DO UPDATE SET upload_bytes = MAX(zivpn_traffic_sessions.upload_bytes, excluded.upload_bytes), download_bytes = MAX(zivpn_traffic_sessions.download_bytes, excluded.download_bytes), last_seen_at = MAX(zivpn_traffic_sessions.last_seen_at, excluded.last_seen_at)").bind(serverId, deviceId, sessionId, body.upload_bytes, body.download_bytes, now).run();
        const totals = await env.DB.prepare("SELECT upload_bytes, download_bytes, last_metrics_at FROM zivpn_servers WHERE id = ? LIMIT 1").bind(serverId).first();
        return json({ status: "recorded", source: "xxxcore_client_reports", server_id: serverId, server_upload_bytes: totals?.upload_bytes ?? 0, server_download_bytes: totals?.download_bytes ?? 0, last_metrics_at: totals?.last_metrics_at ?? now });
      } catch (error) { console.error("ZIVPN_CLIENT_TRAFFIC_ERROR:", error); return json({ error: "Traffic report failed" }, 503); }
    }
    // CLIENT LOGOUT - ANDROID
    if (
      request.method === "POST" &&
      url.pathname === "/client/logout"
    ) {
      const authorization = request.headers.get("Authorization");

      if (!authorization?.startsWith("Bearer ")) {
        return json({
          error: "Authentication required",
        }, 401);
      }

      const token = authorization.slice(7).trim();

      if (!/^[a-f0-9]{64}$/.test(token)) {
        return json({
          error: "Invalid authentication token",
        }, 401);
      }

      try {
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);

        const result = await env.DB.prepare(
          `UPDATE client_auth_sessions
           SET revoked = 1,
               last_seen_at = ?
           WHERE token_hash = ?
             AND revoked = 0
             AND expires_at > ?`
        )
          .bind(now, tokenHash, now)
          .run();

        if (!result.meta.changes) {
          return json({
            error: "Session already expired or invalid",
          }, 401);
        }

        return json({
          status: "logged_out",
          message: "Client session successfully revoked",
        });

      } catch (error) {
        console.error("CLIENT_LOGOUT_ERROR:", error);

        return json({
          error: "Unable to logout client",
        }, 500);
      }
    }

    // CLIENT USAGE - ANDROID
    if (
      request.method === "GET" &&
      url.pathname === "/client/usage"
    ) {
      const authorization = request.headers.get("Authorization");

      if (!authorization?.startsWith("Bearer ")) {
        return json({
          error: "Authentication required",
        }, 401);
      }

      const token = authorization.slice(7).trim();

      if (!/^[a-f0-9]{64}$/.test(token)) {
        return json({
          error: "Invalid authentication token",
        }, 401);
      }

      try {
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);

        // VERIFY CLIENT SESSION
        const session = await env.DB.prepare(
          `SELECT
             s.id AS session_id,
             s.client_id,
             s.expires_at,
             c.username,
             c.active
           FROM client_auth_sessions s
           INNER JOIN clients c ON c.id = s.client_id
           WHERE s.token_hash = ?
             AND s.revoked = 0
             AND s.expires_at > ?
           LIMIT 1`
        )
          .bind(tokenHash, now)
          .first<{
            session_id: string;
            client_id: string;
            expires_at: number;
            username: string;
            active: number;
          }>();

        if (!session) {
          return json({
            error: "Session expired or invalid",
          }, 401);
        }

        if (session.active !== 1) {
          return json({
            error: "Client account is disabled",
          }, 403);
        }

        // FIND ACTIVE SUBSCRIPTION
        const subscription = await env.DB.prepare(
          `SELECT
             id,
             plan_name,
             starts_at,
             expires_at,
             quota_bytes
           FROM client_subscriptions
           WHERE client_id = ?
             AND status = 'active'
             AND starts_at <= ?
             AND expires_at > ?
           ORDER BY created_at DESC
           LIMIT 1`
        )
          .bind(session.client_id, now, now)
          .first<{
            id: string;
            plan_name: string;
            starts_at: number;
            expires_at: number;
            quota_bytes: number;
          }>();

        if (!subscription) {
          return json({
            error: "Subscription unavailable",
          }, 403);
        }

        // READ CUMULATIVE CLIENT USAGE
        const totalUsage = await env.DB.prepare(
          `SELECT
             upload_bytes,
             download_bytes
           FROM client_usage_totals
           WHERE client_id = ?
           LIMIT 1`
        )
          .bind(session.client_id)
          .first<{
            upload_bytes: number;
            download_bytes: number;
          }>();

        // READ CURRENT SUBSCRIPTION USAGE
        const subscriptionUsage = await env.DB.prepare(
          `SELECT
             upload_bytes,
             download_bytes
           FROM client_subscription_usage
           WHERE subscription_id = ?
           LIMIT 1`
        )
          .bind(subscription.id)
          .first<{
            upload_bytes: number;
            download_bytes: number;
          }>();

        const totalUpload = totalUsage?.upload_bytes ?? 0;
        const totalDownload = totalUsage?.download_bytes ?? 0;

        const subscriptionUpload =
          subscriptionUsage?.upload_bytes ?? 0;

        const subscriptionDownload =
          subscriptionUsage?.download_bytes ?? 0;

        const totalBytes = totalUpload + totalDownload;

        const subscriptionTotalBytes =
          subscriptionUpload + subscriptionDownload;

        const remainingBytes = subscription.quota_bytes === 0
          ? null
          : Math.max(
              0,
              subscription.quota_bytes - subscriptionTotalBytes
            );

        // UPDATE SESSION ACTIVITY
        await env.DB.prepare(
          `UPDATE client_auth_sessions
           SET last_seen_at = ?
           WHERE id = ?
             AND revoked = 0`
        )
          .bind(now, session.session_id)
          .run();

        return json({
          status: "success",
          client: {
            id: session.client_id,
            username: session.username,
          },
          subscription: {
            id: subscription.id,
            plan_name: subscription.plan_name,
            starts_at: subscription.starts_at,
            expires_at: subscription.expires_at,
            quota_bytes: subscription.quota_bytes,
          },
          usage: {
            total: {
              upload_bytes: totalUpload,
              download_bytes: totalDownload,
              total_bytes: totalBytes,
            },
            current_subscription: {
              upload_bytes: subscriptionUpload,
              download_bytes: subscriptionDownload,
              total_bytes: subscriptionTotalBytes,
              quota_bytes: subscription.quota_bytes,
              remaining_bytes: remainingBytes,
              unlimited: subscription.quota_bytes === 0,
            },
          },
        });

      } catch (error) {
        console.error("CLIENT_USAGE_ERROR:", error);

        return json({
          error: "Unable to retrieve client usage",
        }, 500);
      }
    }

    // CLIENT CONFIGS - ANDROID
    if (
      request.method === "GET" &&
      url.pathname === "/client/configs"
    ) {
      const authorization = request.headers.get("Authorization");

      if (!authorization?.startsWith("Bearer ")) {
        return json({
          error: "Authentication required",
        }, 401);
      }

      const token = authorization.slice(7).trim();

      if (!/^[a-f0-9]{64}$/.test(token)) {
        return json({
          error: "Invalid authentication token",
        }, 401);
      }

      try {
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);

        // VERIFY CLIENT SESSION
        const session = await env.DB.prepare(
          `SELECT
             s.id AS session_id,
             s.client_id,
             c.username,
             c.active
           FROM client_auth_sessions s
           INNER JOIN clients c ON c.id = s.client_id
           WHERE s.token_hash = ?
             AND s.revoked = 0
             AND s.expires_at > ?
           LIMIT 1`
        )
          .bind(tokenHash, now)
          .first<{
            session_id: string;
            client_id: string;
            username: string;
            active: number;
          }>();

        if (!session) {
          return json({
            error: "Session expired or invalid",
          }, 401);
        }

        // CHECK CLIENT ACCOUNT
        if (session.active !== 1) {
          return json({
            error: "Client account is disabled",
          }, 403);
        }

        // VERIFY ACTIVE SUBSCRIPTION
        const subscription = await env.DB.prepare(
          `SELECT id
           FROM client_subscriptions
           WHERE client_id = ?
             AND status = 'active'
             AND starts_at <= ?
             AND expires_at > ?
           LIMIT 1`
        )
          .bind(session.client_id, now, now)
          .first<{ id: string }>();

        if (!subscription) {
          return json({
            error: "Subscription unavailable",
          }, 403);
        }

        // FETCH ONLY THIS CLIENT'S ACTIVE CONFIGURATIONS
        const result = await env.DB.prepare(
          `SELECT
             id,
             protocol,
             config_name,
             config_json,
             expires_at,
             created_at,
             updated_at
           FROM client_protocol_configs
           WHERE client_id = ?
             AND enabled = 1
             AND (
               expires_at IS NULL
               OR expires_at > ?
             )
           ORDER BY created_at DESC`
        )
          .bind(session.client_id, now)
          .all<{
            id: string;
            protocol: string;
            config_name: string;
            config_json: string;
            expires_at: number | null;
            created_at: number;
            updated_at: number;
          }>();

        // UPDATE SESSION ACTIVITY
        await env.DB.prepare(
          `UPDATE client_auth_sessions
           SET last_seen_at = ?
           WHERE id = ?
             AND revoked = 0`
        )
          .bind(now, session.session_id)
          .run();

        return json({
          status: "success",
          client: {
            id: session.client_id,
            username: session.username,
          },
          configs: result.results,
          total: result.results.length,
        });

      } catch (error) {
        console.error("CLIENT_CONFIGS_ERROR:", error);

        return json({
          error: "Unable to retrieve client configurations",
        }, 500);
      }
    }

    // CLIENT PROFILE - ANDROID
    if (
      request.method === "GET" &&
      url.pathname === "/client/profile"
    ) {
      const authorization = request.headers.get("Authorization");

      if (!authorization?.startsWith("Bearer ")) {
        return json({
          error: "Authentication required",
        }, 401);
      }

      const token = authorization.slice(7).trim();

      if (!/^[a-f0-9]{64}$/.test(token)) {
        return json({
          error: "Invalid authentication token",
        }, 401);
      }

      try {
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);

        // VERIFY CLIENT SESSION AND LOAD PROFILE
        const profile = await env.DB.prepare(
          `SELECT
             s.id AS session_id,
             s.expires_at AS session_expires_at,
             c.id AS client_id,
             c.username,
             c.active,
             c.created_at
           FROM client_auth_sessions s
           INNER JOIN clients c ON c.id = s.client_id
           WHERE s.token_hash = ?
             AND s.revoked = 0
             AND s.expires_at > ?
           LIMIT 1`
        )
          .bind(tokenHash, now)
          .first<{
            session_id: string;
            session_expires_at: number;
            client_id: string;
            username: string;
            active: number;
            created_at: number;
          }>();

        if (!profile) {
          return json({
            error: "Session expired or invalid",
          }, 401);
        }

        if (profile.active !== 1) {
          await env.DB.prepare(
            `UPDATE client_auth_sessions
             SET revoked = 1
             WHERE id = ?`
          )
            .bind(profile.session_id)
            .run();

          return json({
            error: "Client account is disabled",
          }, 403);
        }

        // UPDATE SESSION ACTIVITY
        await env.DB.prepare(
          `UPDATE client_auth_sessions
           SET last_seen_at = ?
           WHERE id = ?
             AND revoked = 0`
        )
          .bind(now, profile.session_id)
          .run();

        return json({
          status: "success",
          profile: {
            id: profile.client_id,
            username: profile.username,
            account_status: "active",
            created_at: profile.created_at,
          },
          session: {
            expires_at: profile.session_expires_at,
          },
        });

      } catch (error) {
        console.error("CLIENT_PROFILE_ERROR:", error);

        return json({
          error: "Unable to retrieve client profile",
        }, 500);
      }
    }

    // CLIENT SUBSCRIPTION - ANDROID
    if (
      request.method === "GET" &&
      url.pathname === "/client/subscription"
    ) {
      const authorization = request.headers.get("Authorization");

      if (!authorization?.startsWith("Bearer ")) {
        return json({ error: "Unauthorized" }, 401);
      }

      const token = authorization.slice(7).trim();

      if (!/^[a-f0-9]{64}$/.test(token)) {
        return json({ error: "Invalid token" }, 401);
      }

      try {
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);

        const session = await env.DB.prepare(
          `SELECT
             s.id AS session_id,
             s.client_id,
             c.username,
             c.active
           FROM client_auth_sessions s
           INNER JOIN clients c ON c.id = s.client_id
           WHERE s.token_hash = ?
             AND s.revoked = 0
             AND s.expires_at > ?
           LIMIT 1`
        )
          .bind(tokenHash, now)
          .first<{
            session_id: string;
            client_id: string;
            username: string;
            active: number;
          }>();

        if (!session) {
          return json({ error: "Invalid or expired session" }, 401);
        }

        if (session.active !== 1) {
          return json({ error: "Account disabled" }, 403);
        }

        const subscription = await env.DB.prepare(
          `SELECT
             id,
             plan_name,
             status,
             starts_at,
             expires_at,
             quota_bytes,
             created_at,
             updated_at
           FROM client_subscriptions
           WHERE client_id = ?
             AND status = 'active'
             AND starts_at <= ?
             AND expires_at > ?
           ORDER BY created_at DESC
           LIMIT 1`
        )
          .bind(session.client_id, now, now)
          .first<{
            id: string;
            plan_name: string;
            status: string;
            starts_at: number;
            expires_at: number;
            quota_bytes: number;
            created_at: number;
            updated_at: number;
          }>();

        if (!subscription) {
          return json({ error: "No active subscription" }, 403);
        }

        const usage = await env.DB.prepare(
          `SELECT
             upload_bytes,
             download_bytes
           FROM client_subscription_usage
           WHERE subscription_id = ?
           LIMIT 1`
        )
          .bind(subscription.id)
          .first<{
            upload_bytes: number;
            download_bytes: number;
          }>();

        const uploadBytes = usage?.upload_bytes ?? 0;
        const downloadBytes = usage?.download_bytes ?? 0;
        const totalBytes = uploadBytes + downloadBytes;

        const unlimited = subscription.quota_bytes === 0;

        const remainingBytes = unlimited
          ? null
          : Math.max(0, subscription.quota_bytes - totalBytes);

        await env.DB.prepare(
          `UPDATE client_auth_sessions
           SET last_seen_at = ?
           WHERE id = ?
             AND revoked = 0`
        )
          .bind(now, session.session_id)
          .run();

        return json({
          status: "success",
          client: {
            id: session.client_id,
            username: session.username,
          },
          subscription: {
            id: subscription.id,
            plan_name: subscription.plan_name,
            status: subscription.status,
            starts_at: subscription.starts_at,
            expires_at: subscription.expires_at,
            quota_bytes: subscription.quota_bytes,
            created_at: subscription.created_at,
            updated_at: subscription.updated_at,
            usage: {
              upload_bytes: uploadBytes,
              download_bytes: downloadBytes,
              total_bytes: totalBytes,
              remaining_bytes: remainingBytes,
              unlimited,
            },
          },
        });
      } catch (error) {
        console.error("CLIENT_SUBSCRIPTION_ERROR:", error);

        return json(
          { error: "Unable to retrieve client subscription" },
          500
        );
      }
    }

    // ADMIN LOGIN
    if (
      request.method === "POST" &&
      url.pathname === "/admin/login"
    ) {
      try {
        const limit = await checkIpRateLimit(env, request, "admin-login", 5, 900, false);
        if (!limit.allowed) {
          return json({
            error: "Trop de tentatives de connexion administrateur.",
            retry_after: limit.retryAfter,
          }, 429);
        }
      } catch (error) {
        console.error("ADMIN_LOGIN_RATE_LIMIT_ERROR:", error);
        return json({ error: "Service d'authentification temporairement indisponible." }, 503);
      }

      if (!env.XXXCORE_ADMIN_SECRET) {
        return json({ error: "Admin secret not configured" }, 503);
      }

      let body: { adminSecret?: string };

      try {
        body = await request.json();
      } catch {
        try {
          const failedAttempt = await checkIpRateLimit(
            env, request, "admin-login", 5, 900, true
          );
          if (!failedAttempt.allowed) {
            return json({
              error: "Trop de tentatives de connexion administrateur.",
              retry_after: failedAttempt.retryAfter,
            }, 429);
          }
        } catch (error) {
          console.error("ADMIN_LOGIN_RATE_LIMIT_RECORD_ERROR:", error);
          return json({ error: "Service d'authentification temporairement indisponible." }, 503);
        }
        return json({ error: "Invalid JSON" }, 400);
      }

      const suppliedSecret = body.adminSecret;

      if (
        typeof suppliedSecret !== "string" ||
        !constantTimeEqual(suppliedSecret, env.XXXCORE_ADMIN_SECRET)
      ) {
        try {
          const failedAttempt = await checkIpRateLimit(
            env, request, "admin-login", 5, 900, true
          );
          if (!failedAttempt.allowed) {
            return json({
              error: "Trop de tentatives de connexion administrateur.",
              retry_after: failedAttempt.retryAfter,
            }, 429);
          }
        } catch (error) {
          console.error("ADMIN_LOGIN_RATE_LIMIT_RECORD_ERROR:", error);
          return json({ error: "Service d'authentification temporairement indisponible." }, 503);
        }

        try {
          await logAdminAction(
            env,
            "LOGIN_FAILED",
            "Rejected administrator authentication"
          );
        } catch (error) {
          console.error("ADMIN_LOG_ERROR:", error);
        }

        return json({
          error: "ACCÈS REFUSÉ",
          message: "Veuillez Réessayer 🔄🔄🔄",
        }, 403);
      }

      try {
        // A valid administrator secret clears the failed-attempt window.
        const ip = request.headers.get("CF-Connecting-IP") || "unknown";
        const attemptKey = await sha256(`xxxcore-rate:admin-login:${ip}`);
        await env.DB.prepare(
          "DELETE FROM client_login_attempts WHERE attempt_key = ?"
        ).bind(attemptKey).run();

        const token = randomToken();
        const tokenHash = await sha256(token);
        const now = Math.floor(Date.now() / 1000);
        const expiresAt = now + (8 * 60 * 60);

        await env.DB.prepare(
          `INSERT INTO admin_sessions
           (id, token_hash, created_at, expires_at, revoked)
           VALUES (?, ?, ?, ?, 0)`
        )
          .bind(
            crypto.randomUUID(),
            tokenHash,
            now,
            expiresAt
          )
          .run();

        await logAdminAction(
          env,
          "LOGIN_SUCCESS",
          "Administrator session created"
        );

        return json({
          status: "authenticated",
          token,
          token_type: "Bearer",
          expires_at: expiresAt,
        });
      } catch (error) {
        console.error("ADMIN_LOGIN_ERROR:", error);

        return json({
          error: "Unable to create administrator session",
        }, 500);
      }
    }

    // CHECK ADMIN SESSION
    if (
      request.method === "GET" &&
      url.pathname === "/admin/me"
    ) {
      try {
        if (!(await verifySession(request, env))) {
          return json({
            error: "Session expired or invalid",
          }, 403);
        }

        return json({
          status: "authenticated",
          role: "admin",
          brand: "FRANKDEV BUILD",
        });
      } catch (error) {
        console.error("ADMIN_SESSION_ERROR:", error);

        return json({
          error: "Session verification failed",
        }, 500);
      }
    }

    // ADMIN LOGOUT
    if (
      request.method === "POST" &&
      url.pathname === "/admin/logout"
    ) {
      const authorization = request.headers.get("Authorization");

      if (!authorization?.startsWith("Bearer ")) {
        return json({ error: "Session required" }, 403);
      }

      const token = authorization.slice(7).trim();

      if (!/^[a-f0-9]{64}$/.test(token)) {
        return json({ error: "Invalid session" }, 403);
      }

      try {
        const tokenHash = await sha256(token);

        await env.DB.prepare(
          `UPDATE admin_sessions
           SET revoked = 1
           WHERE token_hash = ?`
        )
          .bind(tokenHash)
          .run();

        await logAdminAction(
          env,
          "LOGOUT",
          "Administrator session revoked"
        );

        return json({ status: "logged_out" });
      } catch (error) {
        console.error("ADMIN_LOGOUT_ERROR:", error);

        return json({ error: "Logout failed" }, 500);
      }
    }
    
    // ADMIN REGISTRATION REQUESTS
if (
  request.method === "GET" &&
  url.pathname === "/admin/registration-requests"
) {
  const authError = await requireAdmin(request, env);
  if (authError) return authError;

  try {
    const result = await env.DB.prepare(
      `SELECT id, username, status, created_at
       FROM client_registration_requests
       WHERE status = 'pending'
       ORDER BY created_at ASC`
    ).all();

    return json({
      status: "ok",
      requests: result.results,
      total: result.results.length,
    });

  } catch (error) {
    console.error("REGISTRATION_REQUESTS_ERROR:", error);
    return json({ error: "Impossible de charger les demandes" }, 500);
  }
}

// APPROVE REGISTRATION
const approveRegistrationMatch = url.pathname.match(
  /^\/admin\/registration-requests\/([0-9a-f-]{36})\/approve$/i
);

if (
  request.method === "POST" &&
  approveRegistrationMatch
) {
  const authError = await requireAdmin(request, env);
  if (authError) return authError;

  const requestId = approveRegistrationMatch[1];
  const clientId = crypto.randomUUID();
  const now = Math.floor(Date.now() / 1000);

  try {
    const registration = await env.DB.prepare(
      `SELECT id, username
       FROM client_registration_requests
       WHERE id = ? AND status = 'pending'
       LIMIT 1`
    )
      .bind(requestId)
      .first<{ id: string; username: string }>();

    if (!registration) {
      return json({
        error: "Demande introuvable ou déjà traitée",
      }, 404);
    }

    const existingClient = await env.DB.prepare(
      `SELECT id FROM clients
       WHERE lower(username) = lower(?)
       LIMIT 1`
    )
      .bind(registration.username)
      .first();

    if (existingClient) {
      return json({
        error: "Un compte utilise déjà ce nom d'utilisateur",
      }, 409);
    }

    const results = await env.DB.batch([
      env.DB.prepare(
        `INSERT INTO clients (
          id, username, password_hash, active, created_at
        )
        SELECT ?, username, password_hash, 1, ?
        FROM client_registration_requests
        WHERE id = ?
          AND status = 'pending'
          AND NOT EXISTS (
            SELECT 1 FROM clients
            WHERE lower(username) =
                  lower(client_registration_requests.username)
          )`
      ).bind(clientId, now, requestId),

      env.DB.prepare(
        `UPDATE client_registration_requests
         SET status = 'approved',
             reviewed_at = ?,
             reviewed_by = 'admin',
             password_hash = ''
         WHERE id = ?
           AND status = 'pending'
           AND EXISTS (
             SELECT 1 FROM clients WHERE id = ?
           )`
      ).bind(now, requestId, clientId),

      env.DB.prepare(
        `INSERT INTO admin_logs (id, action, details, created_at)
         SELECT ?, ?, ?, ?
         WHERE EXISTS (
           SELECT 1
           FROM client_registration_requests
           WHERE id = ?
             AND status = 'approved'
             AND reviewed_at = ?
         )`
      ).bind(
        crypto.randomUUID(),
        "REGISTRATION_APPROVED",
        `Registration approved: ${registration.username}`,
        now,
        requestId,
        now
      ),
    ]);

    if (results[0].meta.changes !== 1 ||
        results[1].meta.changes !== 1) {
      return json({
        error: "La demande n'a pas pu être approuvée",
      }, 409);
    }

    return json({
      status: "approved",
      client: {
        id: clientId,
        username: registration.username,
        active: true,
      },
      message: "Compte utilisateur créé",
    }, 201);

  } catch (error) {
    console.error("REGISTRATION_APPROVAL_ERROR:", error);
    return json({ error: "Échec de l'approbation" }, 500);
  }
}

// REJECT REGISTRATION
const rejectRegistrationMatch = url.pathname.match(
  /^\/admin\/registration-requests\/([0-9a-f-]{36})\/reject$/i
);

if (
  request.method === "POST" &&
  rejectRegistrationMatch
) {
  const authError = await requireAdmin(request, env);
  if (authError) return authError;

  const requestId = rejectRegistrationMatch[1];
  const now = Math.floor(Date.now() / 1000);

  try {
    const result = await env.DB.prepare(
      `UPDATE client_registration_requests
       SET status = 'rejected',
           reviewed_at = ?,
           reviewed_by = 'admin',
           password_hash = ''
       WHERE id = ?
         AND status = 'pending'`
    )
      .bind(now, requestId)
      .run();

    if (result.meta.changes === 0) {
      return json({
        error: "Demande introuvable ou déjà traitée",
      }, 404);
    }

    await logAdminAction(
      env,
      "REGISTRATION_REJECTED",
      `Registration request rejected: ${requestId}`
    );

    return json({
      status: "rejected",
      message: "Demande d'inscription refusée",
    });

  } catch (error) {
    console.error("REGISTRATION_REJECTION_ERROR:", error);
    return json({ error: "Échec du refus" }, 500);
  }
}

    // ADMIN - NON-SECRET ZIVPN ENCRYPTION KEY DIAGNOSTIC
    if (url.pathname === "/admin/zivpn/encryption-key-status" && request.method === "GET") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;

      const encodedKey = env.ZIVPN_SYNC_ENCRYPTION_KEY;
      if (!encodedKey) {
        return json({
          status: "invalid",
          configured: false,
          base64_valid: false,
          decoded_bytes: 0,
          aes_256_gcm_importable: false,
          reason: "secret_missing",
        });
      }

      // Accept canonical standard Base64 only; never return or log the secret.
      const canonicalBase64 =
        /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/;
      if (!canonicalBase64.test(encodedKey)) {
        return json({
          status: "invalid",
          configured: true,
          base64_valid: false,
          decoded_bytes: null,
          aes_256_gcm_importable: false,
          reason: "invalid_base64_format",
        });
      }

      let keyBytes: Uint8Array;
      try {
        keyBytes = decodeBase64(encodedKey);
        const canonical = btoa(Array.from(keyBytes, byte => String.fromCharCode(byte)).join(""));
        if (canonical !== encodedKey) {
          return json({
            status: "invalid",
            configured: true,
            base64_valid: false,
            decoded_bytes: keyBytes.length,
            aes_256_gcm_importable: false,
            reason: "non_canonical_base64",
          });
        }
      } catch {
        return json({
          status: "invalid",
          configured: true,
          base64_valid: false,
          decoded_bytes: null,
          aes_256_gcm_importable: false,
          reason: "base64_decode_failed",
        });
      }

      if (keyBytes.length !== 32) {
        return json({
          status: "invalid",
          configured: true,
          base64_valid: true,
          decoded_bytes: keyBytes.length,
          aes_256_gcm_importable: false,
          reason: "wrong_key_length",
        });
      }

      try {
        await crypto.subtle.importKey(
          "raw",
          keyBytes,
          { name: "AES-GCM" },
          false,
          ["encrypt", "decrypt"]
        );
        return json({
          status: "valid",
          configured: true,
          base64_valid: true,
          decoded_bytes: 32,
          aes_256_gcm_importable: true,
          reason: null,
        });
      } catch {
        return json({
          status: "invalid",
          configured: true,
          base64_valid: true,
          decoded_bytes: 32,
          aes_256_gcm_importable: false,
          reason: "aes_gcm_import_failed",
        });
      }
    }

    // ADMIN - MANUALLY MANAGED ZIVPN UDP SERVERS

    if (url.pathname === "/client/app-settings" && request.method === "GET") {
      try {
        const rows = await env.DB.prepare("SELECT setting_key, setting_value FROM app_display_settings WHERE setting_key IN ('app_name', 'app_version')").all<{ setting_key: string; setting_value: string }>();
        const values = Object.fromEntries((rows.results || []).map(row => [row.setting_key, row.setting_value]));
        return json({ status: "ok", app_name: values.app_name || "XXX-CORE VPN", app_version: values.app_version || "1.0.0" });
      } catch (error) {
        console.error("APP_DISPLAY_SETTINGS_ERROR:", error);
        return json({ error: "Paramètres de version indisponibles." }, 503);
      }
    }

    if (url.pathname === "/admin/app-settings" && request.method === "GET") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      try {
        const rows = await env.DB.prepare("SELECT setting_key, setting_value FROM app_display_settings WHERE setting_key IN (\"app_name\", \"app_version\")").all<{ setting_key: string; setting_value: string }>();
        const values = Object.fromEntries((rows.results || []).map(row => [row.setting_key, row.setting_value]));
        return json({ status: "ok", app_name: values.app_name || "XXX-CORE VPN", app_version: values.app_version || "1.0.0" });
      } catch {
        return json({ error: "Paramètres de version indisponibles." }, 503);
      }
    }

    if (url.pathname === "/admin/app-settings" && request.method === "PUT") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      let body: { app_name?: unknown; app_version?: unknown };
      try { body = await request.json(); } catch { return json({ error: "JSON invalide." }, 400); }
      const appName = typeof body.app_name === "string" ? body.app_name.trim() : "";
      const appVersion = typeof body.app_version === "string" ? body.app_version.trim() : "";
      if (!appName || appName.length > 60 || !appVersion || appVersion.length > 24 || !/^[0-9A-Za-z][0-9A-Za-z.+_-]*$/.test(appVersion)) return json({ error: "Nom ou numéro de version invalide." }, 400);
      const now = Math.floor(Date.now() / 1000);
      await env.DB.batch([
        env.DB.prepare("INSERT INTO app_display_settings (setting_key, setting_value, updated_at) VALUES (\"app_name\", ?, ?) ON CONFLICT(setting_key) DO UPDATE SET setting_value = excluded.setting_value, updated_at = excluded.updated_at").bind(appName, now),
        env.DB.prepare("INSERT INTO app_display_settings (setting_key, setting_value, updated_at) VALUES (\"app_version\", ?, ?) ON CONFLICT(setting_key) DO UPDATE SET setting_value = excluded.setting_value, updated_at = excluded.updated_at").bind(appVersion, now)
      ]);
      await logAdminAction(env, "APP_DISPLAY_VERSION_UPDATED", appName + " " + appVersion);
      return json({ status: "updated", app_name: appName, app_version: appVersion });
    }

    if (url.pathname === "/admin/zivpn/servers" && request.method === "GET") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      try {
        const now = Math.floor(Date.now() / 1000);
        const result = await env.DB.prepare("SELECT id, provider, host, udp_port, udp_port_range, country_code, country_name, display_name, access_level, expires_at, status, created_at, updated_at, enabled_time_seconds, enabled_since, total_connections, upload_bytes, download_bytes, active_users, last_metrics_at, health_status FROM zivpn_servers ORDER BY created_at DESC").all<{
          id: string; provider: string; host: string; udp_port: number; udp_port_range: string | null; country_code: string; country_name: string; display_name: string; access_level: string; expires_at: number; status: string; created_at: number; updated_at: number;
          enabled_time_seconds: number; enabled_since: number | null; total_connections: number | null; upload_bytes: number | null; download_bytes: number | null; active_users: number | null; last_metrics_at: number | null; health_status: string;
        }>();
        const servers = (result.results || []).map(server => ({
          ...server,
          effective_status: server.status === "active" && server.expires_at <= now ? "expired" : server.status,
          current_enabled_time_seconds: server.enabled_time_seconds + (server.status === "active" && server.enabled_since ? Math.max(0, now - server.enabled_since) : 0),
        }));
        return json({ status: "ok", servers, total: servers.length });
      } catch (error) {
        console.error("ADMIN_ZIVPN_SERVERS_LIST_ERROR:", error);
        return json({ error: "Impossible de charger les serveurs UDP." }, 500);
      }
    }

    if (url.pathname === "/admin/zivpn/servers" && request.method === "POST") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      if (!env.ZIVPN_SYNC_ENCRYPTION_KEY) return json({ error: "Clé de chiffrement ZIVPN non configurée." }, 503);

      let body: { provider?: unknown; host?: unknown; udp_port?: unknown; udp_port_range?: unknown; udp_password?: unknown; duration_days?: unknown; country_code?: unknown; country_name?: unknown; display_name?: unknown; access_level?: unknown };
      try {
        body = await request.json();
      } catch {
        return json({ error: "JSON invalide." }, 400);
      }

      const provider = typeof body.provider === "string" ? body.provider.trim() : "";
      const countryCode = typeof body.country_code === "string" ? body.country_code.trim().toUpperCase() : "UN";
      const countryName = typeof body.country_name === "string" ? body.country_name.trim() : "Pays non défini";
      const displayName = typeof body.display_name === "string" ? body.display_name.trim() : provider;
      const host = typeof body.host === "string" ? body.host.trim() : "";
      const rawPortRange = typeof body.udp_port_range === "string" ? body.udp_port_range.trim() : "";
      const udpPortRange = rawPortRange || String(body.udp_port ?? "");
      const udpPort = Number(udpPortRange.split(/[,-]/, 1)[0]);
      const udpPassword = body.udp_password;
      const accessLevel = body.access_level === undefined ? "FREE" : body.access_level;
      const durationDays = Number(body.duration_days);
      const validPortRange = udpPortRange.length > 0 && udpPortRange.split(",").every(token => {
        const parts = token.trim().split("-");
        if (parts.length > 2 || parts.some(part => !/^\d{1,5}$/.test(part))) return false;
        const first = Number(parts[0]);
        const last = Number(parts[1] ?? parts[0]);
        return first >= 1 && first <= 65535 && last >= first && last <= 65535;
      });

      if (accessLevel !== "FREE" && accessLevel !== "PREMIUM") return json({ error: "Accès serveur invalide (FREE ou PREMIUM)." }, 400);
      if (!provider || provider.length > 100 || /[\u0000-\u001F\u007F]/.test(provider)) return json({ error: "Nom du fournisseur invalide (1 à 100 caractères)." }, 400);
      if (!/^[A-Z]{2}$/.test(countryCode) || !countryName || countryName.length > 80 || displayName.length > 100) return json({ error: "Pays ou nom du serveur invalide." }, 400);
      if (!host || host.length > 253 || !/^[a-zA-Z0-9.-]+$/.test(host) || host.startsWith(".") || host.endsWith(".") || host.includes("..")) return json({ error: "Adresse IP ou nom d'hôte invalide." }, 400);
      if (!validPortRange || !Number.isInteger(udpPort) || udpPort < 1 || udpPort > 65535) return json({ error: "Port UDP ou plage invalide (ex. 5667 ou 6000-19999)." }, 400);
      if (typeof udpPassword !== "string" || !udpPassword.trim() || udpPassword.length > 128 || /[\u0000-\u001F\u007F]/.test(udpPassword)) return json({ error: "Mot de passe UDP invalide (1 à 128 caractères)." }, 400);
      if (!Number.isInteger(durationDays) || durationDays < 1 || durationDays > 3650) return json({ error: "La durée doit être comprise entre 1 et 3650 jours." }, 400);

      try {
        const now = Math.floor(Date.now() / 1000);
        const id = crypto.randomUUID();
        const encrypted = await encryptZivpnPassword(udpPassword, env.ZIVPN_SYNC_ENCRYPTION_KEY);
        const expiresAt = now + durationDays * 86400;

        await env.DB.batch([
          env.DB.prepare("INSERT INTO zivpn_servers (id, provider, host, udp_port, udp_port_range, udp_password_ciphertext, country_code, country_name, display_name, access_level, expires_at, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?, ?)")
            .bind(id, provider, host, udpPort, udpPortRange, encrypted, countryCode, countryName, displayName, accessLevel, expiresAt, now, now),
          env.DB.prepare("INSERT INTO admin_logs (id, action, details, created_at) VALUES (?, ?, ?, ?)")
            .bind(crypto.randomUUID(), "ZIVPN_SERVER_CREATED", "UDP server created: provider=" + provider + "; host=" + host + "; ports=" + udpPortRange, now),
        ]);

        return json({
          status: "created",
          server: { id, provider, host, udp_port: udpPort, udp_port_range: udpPortRange, country_code: countryCode, country_name: countryName, display_name: displayName, access_level: accessLevel, expires_at: expiresAt, status: "active" },
          message: "Serveur UDP enregistré. Le mot de passe est chiffré dans D1.",
        }, 201);
      } catch (error) {
        console.error("ADMIN_ZIVPN_SERVER_CREATE_ERROR:", error);
        return json({ error: "Création du serveur UDP impossible." }, 500);
      }
    }

    const zivpnServerMatch = url.pathname.match(/^\/admin\/zivpn\/servers\/([0-9a-f-]{36})$/i);
    if (zivpnServerMatch && request.method === "PATCH") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      let body: { status?: unknown; duration_days?: unknown; provider?: unknown; display_name?: unknown; host?: unknown; udp_port_range?: unknown; country_code?: unknown; country_name?: unknown; udp_password?: unknown; access_level?: unknown };
      try { body = await request.json(); } catch { return json({ error: "JSON invalide." }, 400); }
      const id = zivpnServerMatch[1];
      try {
        const server = await env.DB.prepare("SELECT id, host, expires_at FROM zivpn_servers WHERE id = ? LIMIT 1").bind(id).first<{ id: string; host: string; expires_at: number }>();
        if (!server) return json({ error: "Serveur UDP introuvable." }, 404);
        const now = Math.floor(Date.now() / 1000);
        if (body.provider !== undefined || body.display_name !== undefined || body.host !== undefined || body.udp_port_range !== undefined || body.country_code !== undefined || body.country_name !== undefined || body.udp_password !== undefined || body.access_level !== undefined) {
          const provider = typeof body.provider === "string" ? body.provider.trim() : "";
          const displayName = typeof body.display_name === "string" ? body.display_name.trim() : provider;
          const host = typeof body.host === "string" ? body.host.trim() : "";
          const portRange = typeof body.udp_port_range === "string" ? body.udp_port_range.trim() : "";
          const countryCode = typeof body.country_code === "string" ? body.country_code.trim().toUpperCase() : "";
          const countryName = typeof body.country_name === "string" ? body.country_name.trim() : "";
          const accessLevel = body.access_level === undefined ? "FREE" : body.access_level;
          if (accessLevel !== "FREE" && accessLevel !== "PREMIUM") return json({ error: "Accès serveur invalide (FREE ou PREMIUM)." }, 400);
          const validPorts = portRange.length > 0 && portRange.split(",").every(token => {
            const parts = token.trim().split("-");
            if (parts.length > 2 || parts.some(part => !/^\d{1,5}$/.test(part))) return false;
            const first = Number(parts[0]); const last = Number(parts[1] ?? parts[0]);
            return first >= 1 && first <= 65535 && last >= first && last <= 65535;
          });
          if (!provider || provider.length > 100 || !displayName || displayName.length > 100) return json({ error: "Nom du serveur invalide." }, 400);
          if (!host || host.length > 253 || !/^[a-zA-Z0-9.-]+$/.test(host) || host.startsWith(".") || host.endsWith(".") || host.includes("..")) return json({ error: "Adresse IP ou hôte invalide." }, 400);
          if (!validPorts) return json({ error: "Port ou plage UDP invalide." }, 400);
          if (!/^[A-Z]{2}$/.test(countryCode) || !countryName || countryName.length > 80) return json({ error: "Pays invalide." }, 400);
          const udpPort = Number(portRange.split(/[,-]/, 1)[0]);
          const updates = ["provider = ?", "display_name = ?", "host = ?", "udp_port = ?", "udp_port_range = ?", "country_code = ?", "country_name = ?", "access_level = ?", "updated_at = ?"];
          const values: unknown[] = [provider, displayName, host, udpPort, portRange, countryCode, countryName, accessLevel, now];
          if (body.udp_password !== undefined && body.udp_password !== "") {
            if (typeof body.udp_password !== "string" || body.udp_password.length > 128 || /[\u0000-\u001F\u007F]/.test(body.udp_password)) return json({ error: "Mot de passe UDP invalide." }, 400);
            if (!env.ZIVPN_SYNC_ENCRYPTION_KEY) return json({ error: "Clé de chiffrement ZIVPN non configurée." }, 503);
            updates.push("udp_password_ciphertext = ?");
            values.push(await encryptZivpnPassword(body.udp_password, env.ZIVPN_SYNC_ENCRYPTION_KEY));
          }
          values.push(id);
          await env.DB.prepare("UPDATE zivpn_servers SET " + updates.join(", ") + " WHERE id = ?").bind(...values).run();
          await logAdminAction(env, "ZIVPN_SERVER_EDITED", "UDP server edited: " + host);
          return json({ status: "updated", message: "Configuration du serveur modifiée." });
        }
        if (body.status !== undefined) {
          if (body.status !== "active" && body.status !== "suspended" && body.status !== "disabled") return json({ error: "Statut invalide." }, 400);
          await env.DB.prepare("UPDATE zivpn_servers SET status = ?, updated_at = ? WHERE id = ?").bind(body.status, now, id).run();
          await logAdminAction(env, "ZIVPN_SERVER_STATUS_CHANGED", "UDP server " + server.host + ": status=" + body.status);
          return json({ status: "updated", server_status: body.status });
        }
        const durationDays = Number(body.duration_days);
        if (!Number.isInteger(durationDays) || durationDays < 1 || durationDays > 3650) return json({ error: "La durée doit être comprise entre 1 et 3650 jours." }, 400);
        const expiresAt = Math.max(now, server.expires_at) + durationDays * 86400;
        await env.DB.prepare("UPDATE zivpn_servers SET expires_at = ?, status = 'active', updated_at = ? WHERE id = ?").bind(expiresAt, now, id).run();
        await logAdminAction(env, "ZIVPN_SERVER_RENEWED", "UDP server " + server.host + " renewed for " + durationDays + " days");
        return json({ status: "renewed", expires_at: expiresAt });
      } catch (error) {
        console.error("ADMIN_ZIVPN_SERVER_UPDATE_ERROR:", error);
        return json({ error: "Mise à jour du serveur UDP impossible." }, 500);
      }
    }
    if (zivpnServerMatch && request.method === "DELETE") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      const id = zivpnServerMatch[1];
      try {
        const result = await env.DB.prepare("UPDATE zivpn_servers SET status = 'disabled', updated_at = ? WHERE id = ?").bind(Math.floor(Date.now() / 1000), id).run();
        if (!result.meta.changes) return json({ error: "Serveur UDP introuvable." }, 404);
        await logAdminAction(env, "ZIVPN_SERVER_DISABLED", "UDP server disabled: " + id);
        return json({ status: "disabled", message: "Serveur désactivé. Historique conservé." });
      } catch (error) {
        console.error("ADMIN_ZIVPN_SERVER_DISABLE_ERROR:", error);
        return json({ error: "Désactivation du serveur UDP impossible." }, 500);
      }
    }
    // ADMIN ZIVPN UDP ACCOUNT MANAGEMENT
    if (
      request.method === "GET" &&
      url.pathname === "/admin/zivpn/accounts"
    ) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      try {
        const now = Math.floor(Date.now() / 1000);
        const result = await env.DB.prepare(
          `SELECT id, username, expires_at, quota_bytes, upload_bytes,
                  download_bytes, status, created_at, updated_at
           FROM zivpn_accounts
           ORDER BY created_at DESC`
        ).all<{
          id: string; username: string; expires_at: number;
          quota_bytes: number; upload_bytes: number; download_bytes: number;
          status: string; created_at: number; updated_at: number;
        }>();
        const accounts = (result.results || []).map(account => ({
          ...account,
          effective_status: account.status === "active" && account.expires_at <= now
            ? "expired" : account.status,
        }));
        return json({ status: "ok", accounts, total: accounts.length });
      } catch (error) {
        console.error("ADMIN_ZIVPN_LIST_ERROR:", error);
        return json({ error: "Impossible de charger les comptes ZIVPN." }, 500);
      }
    }

    if (
      request.method === "POST" &&
      url.pathname === "/admin/zivpn/accounts"
    ) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      if (!env.ZIVPN_SYNC_ENCRYPTION_KEY) {
        return json({ error: "Clé de chiffrement ZIVPN non configurée." }, 503);
      }
      let body: {
        username?: unknown; password?: unknown;
        duration_days?: unknown; quota_bytes?: unknown;
      };
      try { body = await request.json(); }
      catch { return json({ error: "JSON invalide." }, 400); }

      const username = typeof body.username === "string"
        ? body.username.trim().toLowerCase() : "";
      const password = body.password;
      const durationDays = Number(body.duration_days);
      const quotaBytes = Number(body.quota_bytes ?? 0);

      if (!/^[a-z0-9_.-]{3,32}$/.test(username)) {
        return json({ error: "Identifiant invalide (3 à 32 caractères)." }, 400);
      }
      if (
        typeof password !== "string" || password.length < 10 ||
        password.length > 128 || /[\u0000-\u001F\u007F]/.test(password)
      ) {
        return json({ error: "Le mot de passe doit contenir 10 à 128 caractères sans caractère de contrôle." }, 400);
      }
      if (!Number.isInteger(durationDays) || durationDays < 1 || durationDays > 3650) {
        return json({ error: "La durée doit être comprise entre 1 et 3650 jours." }, 400);
      }
      if (!Number.isSafeInteger(quotaBytes) || quotaBytes < 0) {
        return json({ error: "Quota invalide (0 = illimité)." }, 400);
      }

      try {
        const existing = await env.DB.prepare(
          "SELECT id FROM zivpn_accounts WHERE username = ? COLLATE NOCASE LIMIT 1"
        ).bind(username).first();
        if (existing) return json({ error: "Cet identifiant ZIVPN existe déjà." }, 409);

        const now = Math.floor(Date.now() / 1000);
        const id = crypto.randomUUID();
        const passwordHash = await hashPassword(password);
        const passwordCiphertext = await encryptZivpnPassword(
          password, env.ZIVPN_SYNC_ENCRYPTION_KEY
        );
        const expiresAt = now + durationDays * 86400;

        await env.DB.batch([
          env.DB.prepare(
            `INSERT INTO zivpn_accounts
             (id, username, password_hash, expires_at, quota_bytes,
              upload_bytes, download_bytes, status, created_at, updated_at,
              password_ciphertext)
             VALUES (?, ?, ?, ?, ?, 0, 0, 'active', ?, ?, ?)`
          ).bind(id, username, passwordHash, expiresAt, quotaBytes, now, now, passwordCiphertext),
          env.DB.prepare(
            `INSERT INTO admin_logs (id, action, details, created_at)
             VALUES (?, ?, ?, ?)`
          ).bind(crypto.randomUUID(), "ZIVPN_ACCOUNT_CREATED",
            `ZIVPN account created: ${username}; duration=${durationDays} days; quota=${quotaBytes}`, now),
        ]);
        return json({
          status: "created",
          account: { id, username, expires_at: expiresAt, quota_bytes: quotaBytes, status: "active" },
          message: "Compte ZIVPN créé. Il sera chargé au prochain cycle de synchronisation.",
        }, 201);
      } catch (error) {
        console.error("ADMIN_ZIVPN_CREATE_ERROR:", error);
        return json({ error: "Création du compte ZIVPN impossible." }, 500);
      }
    }

    const zivpnAccountMatch = url.pathname.match(
      /^\/admin\/zivpn\/accounts\/([0-9a-f-]{36})$/i
    );
    if (zivpnAccountMatch && request.method === "PATCH") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      let body: { status?: unknown; duration_days?: unknown };
      try { body = await request.json(); }
      catch { return json({ error: "JSON invalide." }, 400); }

      const accountId = zivpnAccountMatch[1];
      try {
        const account = await env.DB.prepare(
          "SELECT id, username, expires_at, status FROM zivpn_accounts WHERE id = ? LIMIT 1"
        ).bind(accountId).first<{
          id: string; username: string; expires_at: number; status: string;
        }>();
        if (!account) return json({ error: "Compte ZIVPN introuvable." }, 404);

        const now = Math.floor(Date.now() / 1000);
        if (body.status !== undefined) {
          if (body.status !== "active" && body.status !== "suspended" && body.status !== "disabled") {
            return json({ error: "Statut invalide." }, 400);
          }
          await env.DB.prepare(
            "UPDATE zivpn_accounts SET status = ?, updated_at = ? WHERE id = ?"
          ).bind(body.status, now, accountId).run();
          await logAdminAction(env, "ZIVPN_ACCOUNT_STATUS_CHANGED",
            `ZIVPN account ${account.username}: status=${body.status}`);
          return json({ status: "updated", username: account.username, account_status: body.status });
        }

        const durationDays = Number(body.duration_days);
        if (!Number.isInteger(durationDays) || durationDays < 1 || durationDays > 3650) {
          return json({ error: "La durée de renouvellement doit être comprise entre 1 et 3650 jours." }, 400);
        }
        const expiresAt = Math.max(now, account.expires_at) + durationDays * 86400;
        await env.DB.prepare(
          "UPDATE zivpn_accounts SET expires_at = ?, status = 'active', updated_at = ? WHERE id = ?"
        ).bind(expiresAt, now, accountId).run();
        await logAdminAction(env, "ZIVPN_ACCOUNT_RENEWED",
          `ZIVPN account ${account.username} renewed for ${durationDays} days`);
        return json({ status: "renewed", username: account.username, expires_at: expiresAt });
      } catch (error) {
        console.error("ADMIN_ZIVPN_UPDATE_ERROR:", error);
        return json({ error: "Mise à jour du compte ZIVPN impossible." }, 500);
      }
    }

    if (zivpnAccountMatch && request.method === "DELETE" &&
        url.searchParams.get("permanent") === "true") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      const accountId = zivpnAccountMatch[1];
      try {
        const account = await env.DB.prepare(
          "SELECT id, username FROM zivpn_accounts WHERE id = ? LIMIT 1"
        ).bind(accountId).first<{ id: string; username: string }>();
        if (!account) return json({ error: "Compte ZIVPN introuvable." }, 404);

        const now = Math.floor(Date.now() / 1000);
        await env.DB.batch([
          env.DB.prepare("DELETE FROM zivpn_accounts WHERE id = ?").bind(accountId),
          env.DB.prepare(
            "INSERT INTO admin_logs (id, action, details, created_at) VALUES (?, ?, ?, ?)"
          ).bind(
            crypto.randomUUID(),
            "ZIVPN_ACCOUNT_PERMANENTLY_DELETED",
            `ZIVPN account permanently deleted: ${account.username} (${accountId})`,
            now
          ),
        ]);
        return json({
          status: "deleted",
          username: account.username,
          message: "Compte ZIVPN supprimé définitivement."
        });
      } catch (error) {
        console.error("ADMIN_ZIVPN_PERMANENT_DELETE_ERROR:", error);
        return json({ error: "Suppression définitive du compte ZIVPN impossible." }, 500);
      }
    }

    if (zivpnAccountMatch && request.method === "DELETE") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      const accountId = zivpnAccountMatch[1];
      const now = Math.floor(Date.now() / 1000);
      try {
        const result = await env.DB.prepare(
          "UPDATE zivpn_accounts SET status = 'disabled', updated_at = ? WHERE id = ?"
        ).bind(now, accountId).run();
        if (!result.meta.changes) return json({ error: "Compte ZIVPN introuvable." }, 404);
        await logAdminAction(env, "ZIVPN_ACCOUNT_DISABLED",
          `ZIVPN account disabled: ${accountId}`);
        return json({ status: "disabled", message: "Compte désactivé et historique conservé." });
      } catch (error) {
        console.error("ADMIN_ZIVPN_DISABLE_ERROR:", error);
        return json({ error: "Désactivation du compte ZIVPN impossible." }, 500);
      }
    }

    // ADMIN CLIENT LIST AND CREATION
    if (
      url.pathname === "/admin/clients" &&
      (request.method === "GET" || request.method === "POST")
    ) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;

      if (request.method === "POST") {
        let body: {
          username?: string;
          password?: string;
        };

        try {
          body = await request.json();
        } catch {
          return json({ error: "Invalid JSON" }, 400);
        }

        const username = body.username?.trim().toLowerCase();
        const password = body.password;

        if (
          !username ||
          !/^[a-z0-9_.-]{3,32}$/.test(username)
        ) {
          return json({ error: "Invalid username" }, 400);
        }

        if (
          typeof password !== "string" ||
          password.length < 10 ||
          password.length > 128
        ) {
          return json({
            error: "Password must contain 10 to 128 characters",
          }, 400);
        }

        try {
          const id = crypto.randomUUID();
          const passwordHash = await hashPassword(password);
          const createdAt = Math.floor(Date.now() / 1000);

          // Création du client et journalisation dans une transaction D1.
          await env.DB.batch([
            env.DB.prepare(
              `INSERT INTO clients
               (id, username, password_hash, active, created_at)
               VALUES (?, ?, ?, 1, ?)`
            ).bind(id, username, passwordHash, createdAt),

            env.DB.prepare(
              `INSERT INTO admin_logs
               (id, action, details, created_at)
               VALUES (?, ?, ?, ?)`
            ).bind(
              crypto.randomUUID(),
              "CLIENT_CREATED",
              `Client created: ${username}`,
              createdAt
            ),
          ]);

          return json({
            status: "created",
            client: {
              id,
              username,
              active: true,
              created_at: createdAt,
            },
          }, 201);
        } catch (error) {
          console.error("CLIENT_CREATE_ERROR:", error);

          return json({
            error: "Client creation failed. Check Worker logs.",
          }, 500);
        }
      }

      try {
        const now = Math.floor(Date.now() / 1000);
        const result = await env.DB.prepare(
          `SELECT c.id, c.username, c.active, c.created_at,
             (
               SELECT CASE
                 WHEN s.status = 'active' AND s.starts_at > ? THEN 'scheduled'
                 WHEN s.status = 'active' AND s.expires_at <= ? THEN 'expired'
                 ELSE s.status
               END
               FROM client_subscriptions s
               WHERE s.client_id = c.id
               ORDER BY s.created_at DESC
               LIMIT 1
             ) AS subscription_status,
             CASE WHEN EXISTS (
               SELECT 1 FROM client_subscriptions s
               WHERE s.client_id = c.id AND s.status = 'active' AND s.starts_at <= ? AND s.expires_at > ?
             ) THEN 'PAID' ELSE 'FREE' END AS access_mode
           FROM clients c ORDER BY c.created_at DESC`
        ).bind(now, now, now, now).all();

        return json({
          status: "ok",
          clients: result.results,
        });
      } catch (error) {
        console.error("CLIENT_LIST_ERROR:", error);

        return json({ error: "Database query failed" }, 500);
      }
    }


    // ADMIN FREE VPN SESSIONS - isolated from subscription accounts
    if (request.method === "GET" && url.pathname === "/admin/free-vpn-sessions") {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;
      try {
        const now = Math.floor(Date.now() / 1000);
        const result = await env.DB.prepare(
          `SELECT session_id, profile_id, profile_name, username, server_address, protocol, status, connected_at, last_seen_at, disconnected_at,
             CASE WHEN status='disconnected' THEN 'disconnected' WHEN last_seen_at >= ? THEN 'active' ELSE 'offline' END AS presence_status
           FROM free_vpn_sessions ORDER BY last_seen_at DESC LIMIT 200`
        ).bind(now - 180).all();
        return json({ status: "ok", access_mode: "FREE", server_time: now, sessions: result.results });
      } catch (error) {
        console.error("ADMIN_FREE_VPN_SESSIONS_ERROR:", error);
        return json({ error: "Unable to retrieve free VPN sessions" }, 500);
      }
    }

    // ADMIN ONLINE CLIENTS - REAL CLIENT PRESENCE
    if (
      request.method === "GET" &&
      url.pathname === "/admin/clients/online"
    ) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;

      try {
        const now = Math.floor(Date.now() / 1000);

        // Activité récente : 45 secondes.
        const activeSince = now - 45;

        // Présence inactive : jusqu'à 180 secondes.
        const idleSince = now - 180;

        const result = await env.DB.prepare(
          `SELECT
             c.id AS client_id,
             c.username,
             c.active AS account_active,
             s.id AS session_id,
             s.created_at AS connected_at,
             s.last_seen_at,
             CASE
               WHEN c.active != 1 THEN 'disabled'
               WHEN s.id IS NULL THEN 'offline'
               WHEN s.last_seen_at >= ? THEN 'active'
               WHEN s.last_seen_at >= ? THEN 'idle'
               ELSE 'offline'
             END AS presence_status
           FROM clients c
           LEFT JOIN client_auth_sessions s
             ON s.id = (
               SELECT auth.id
               FROM client_auth_sessions auth
               WHERE auth.client_id = c.id
                 AND auth.revoked = 0
                 AND auth.expires_at > ?
               ORDER BY auth.last_seen_at DESC
               LIMIT 1
             )
           ORDER BY
             CASE
               WHEN s.last_seen_at >= ? THEN 0
               WHEN s.last_seen_at >= ? THEN 1
               ELSE 2
             END,
             c.username COLLATE NOCASE ASC`
        )
          .bind(
            activeSince,
            idleSince,
            now,
            activeSince,
            idleSince
          )
          .all<{
            client_id: string;
            username: string;
            account_active: number;
            session_id: string | null;
            connected_at: number | null;
            last_seen_at: number | null;
            presence_status: string;
          }>();

        const clients = result.results;

        const activeCount = clients.filter(
          client => client.presence_status === "active"
        ).length;

        const idleCount = clients.filter(
          client => client.presence_status === "idle"
        ).length;

        const offlineCount = clients.filter(
          client =>
            client.presence_status === "offline" ||
            client.presence_status === "disabled"
        ).length;

        return json({
          status: "ok",
          online_count: activeCount + idleCount,
          active_count: activeCount,
          idle_count: idleCount,
          offline_count: offlineCount,
          server_time: now,
          thresholds: {
            active_seconds: 45,
            idle_seconds: 180,
          },
          clients,
        });

      } catch (error) {
        console.error("ONLINE_CLIENTS_ERROR:", error);

        return json({
          error: "Unable to retrieve online clients",
        }, 500);
      }
    }

    // ADMIN DISCONNECT CLIENT SESSION
    const disconnectMatch = url.pathname.match(
      /^\/admin\/clients\/sessions\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\/disconnect$/i
    );

    if (
      request.method === "POST" &&
      disconnectMatch
    ) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;

      const sessionId = disconnectMatch[1];
      const now = Math.floor(Date.now() / 1000);

      try {
        const results = await env.DB.batch([
          env.DB.prepare(
            `UPDATE client_auth_sessions
             SET revoked = 1
             WHERE id = ?
               AND revoked = 0
               AND expires_at > ?`
          ).bind(sessionId, now),

          env.DB.prepare(
            `INSERT INTO admin_logs
             (id, action, details, created_at)
             SELECT ?, ?, ?, ?
             WHERE changes() > 0`
          ).bind(
            crypto.randomUUID(),
            "CLIENT_AUTH_SESSION_REVOKED",
            `Client authentication session revoked: ${sessionId}`,
            now
          ),
        ]);

        if (results[0].meta.changes === 0) {
          return json({
            error: "Session not found or already disconnected",
          }, 404);
        }

        return json({
          status: "disconnected",
          session_id: sessionId,
          disconnected_at: now,
        });
      } catch (error) {
        console.error("CLIENT_DISCONNECT_ERROR:", error);

        return json({
          error: "Unable to disconnect client session",
        }, 500);
      }
    }

    // ADMIN PERMANENT CLIENT DELETE
    const clientDeleteMatch = url.pathname.match(
      /^\/admin\/clients\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/i
    );

    if (
      request.method === "DELETE" &&
      clientDeleteMatch
    ) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;

      const clientId = clientDeleteMatch[1];
      const now = Math.floor(Date.now() / 1000);

      try {
        const client = await env.DB.prepare(
          `SELECT username
           FROM clients
           WHERE id = ?
           LIMIT 1`
        )
          .bind(clientId)
          .first<{ username: string }>();

        if (!client) {
          return json({ error: "Client not found" }, 404);
        }

        const results = await env.DB.batch([
          // Révoquer les sessions Android actuelles
          env.DB.prepare(
            `UPDATE client_auth_sessions
             SET revoked = 1
             WHERE client_id = ?
               AND revoked = 0`
          ).bind(clientId),

          // Révoquer les anciennes sessions VPN
          env.DB.prepare(
            `UPDATE client_sessions
             SET revoked = 1,
                 disconnected_at = ?
             WHERE client_id = ?
               AND revoked = 0`
          ).bind(now, clientId),

          env.DB.prepare(
            `DELETE FROM client_configs
             WHERE client_id = ?`
          ).bind(clientId),

          env.DB.prepare(
            `DELETE FROM client_protocol_configs
             WHERE client_id = ?`
          ).bind(clientId),

          env.DB.prepare(
            `DELETE FROM client_subscriptions
             WHERE client_id = ?`
          ).bind(clientId),

          env.DB.prepare(
            `DELETE FROM client_usage_totals
             WHERE client_id = ?`
          ).bind(clientId),

          env.DB.prepare(
            `DELETE FROM client_sessions
             WHERE client_id = ?`
          ).bind(clientId),

          // Supprimer les sessions Android révoquées
          env.DB.prepare(
            `DELETE FROM client_auth_sessions
             WHERE client_id = ?`
          ).bind(clientId),

          env.DB.prepare(
            `DELETE FROM clients
             WHERE id = ?`
          ).bind(clientId),

          env.DB.prepare(
            `INSERT INTO admin_logs
             (id, action, details, created_at)
             VALUES (?, ?, ?, ?)`
          ).bind(
            crypto.randomUUID(),
            "CLIENT_DELETED",
            `Client permanently deleted: ${client.username} (${clientId})`,
            now
          ),
        ]);

        if (results[8].meta.changes === 0) {
          return json({
            error: "Client deletion failed",
          }, 409);
        }

        return json({
          status: "deleted",
          client_id: clientId,
          username: client.username,
          deleted_at: now,
          auth_sessions_revoked: results[0].meta.changes,
          vpn_sessions_revoked: results[1].meta.changes,
          configurations_deleted: true,
          protocol_configs_deleted: true,
          subscriptions_deleted: true,
          usage_totals_deleted: true,
        });
      } catch (error) {
        console.error("CLIENT_DELETE_ERROR:", error);

        return json({
          error: "Unable to permanently delete client",
        }, 500);
      }
    }

    // ADMIN ENABLE / DISABLE CLIENT
    const clientStatusMatch = url.pathname.match(
      /^\/admin\/clients\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\/status$/i
    );

    if (
      request.method === "PATCH" &&
      clientStatusMatch
    ) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;

      let body: { active?: boolean };

      try {
        body = await request.json();
      } catch {
        return json({ error: "Invalid JSON" }, 400);
      }

      if (typeof body.active !== "boolean") {
        return json({
          error: "The active field must be true or false",
        }, 400);
      }

      const clientId = clientStatusMatch[1];
      const active = body.active;
      const now = Math.floor(Date.now() / 1000);

      try {
        const statements = [
          env.DB.prepare(
            `UPDATE clients
             SET active = ?
             WHERE id = ?`
          ).bind(active ? 1 : 0, clientId),
        ];

        if (!active) {
          // Révoquer les sessions Android actuelles
          statements.push(
            env.DB.prepare(
              `UPDATE client_auth_sessions
               SET revoked = 1
               WHERE client_id = ?
                 AND revoked = 0`
            ).bind(clientId)
          );

          // Révoquer également les anciennes sessions VPN
          statements.push(
            env.DB.prepare(
              `UPDATE client_sessions
               SET revoked = 1,
                   disconnected_at = ?
               WHERE client_id = ?
                 AND revoked = 0`
            ).bind(now, clientId)
          );
        }

        statements.push(
          env.DB.prepare(
            `INSERT INTO admin_logs
             (id, action, details, created_at)
             SELECT ?, ?, ?, ?
             WHERE EXISTS (
               SELECT 1 FROM clients WHERE id = ?
             )`
          ).bind(
            crypto.randomUUID(),
            active ? "CLIENT_ENABLED" : "CLIENT_DISABLED",
            `Client ${clientId} ${active ? "enabled" : "disabled"}`,
            now,
            clientId
          )
        );

        const results = await env.DB.batch(statements);

        if (results[0].meta.changes === 0) {
          return json({ error: "Client not found" }, 404);
        }

        return json({
          status: "updated",
          client: {
            id: clientId,
            active,
          },
          revoked_auth_session_count: !active
            ? results[1].meta.changes
            : 0,
          revoked_vpn_session_count: !active
            ? results[2].meta.changes
            : 0,
        });
      } catch (error) {
        console.error("CLIENT_STATUS_UPDATE_ERROR:", error);

        return json({
          error: "Client status update failed",
        }, 500);
      }
    }

    // ADMIN CLIENT SUBSCRIPTION MANAGEMENT
    const subscriptionMatch = url.pathname.match(
      /^\/admin\/clients\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\/subscription$/i
    );

    if (
      subscriptionMatch &&
      ["GET", "POST", "PATCH"].includes(request.method)
    ) {
      const authError = await requireAdmin(request, env);
      if (authError) return authError;

      const clientId = subscriptionMatch[1];
      const now = Math.floor(Date.now() / 1000);

      try {
        const client = await env.DB.prepare(
          `SELECT id, username, active
           FROM clients
           WHERE id = ?
           LIMIT 1`
        )
          .bind(clientId)
          .first<{
            id: string;
            username: string;
            active: number;
          }>();

        if (!client) {
          return json({ error: "Client not found" }, 404);
        }

        // GET - CONSULT SUBSCRIPTION
        if (request.method === "GET") {
          const subscription = await env.DB.prepare(
            `SELECT
               id,
               client_id,
               plan_name,
               status,
               starts_at,
               expires_at,
               quota_bytes,
               created_at,
               updated_at
             FROM client_subscriptions
             WHERE client_id = ?
             ORDER BY created_at DESC
             LIMIT 1`
          )
            .bind(clientId)
            .first<{
              id: string;
              client_id: string;
              plan_name: string;
              status: string;
              starts_at: number;
              expires_at: number;
              quota_bytes: number;
              created_at: number;
              updated_at: number;
            }>();

          // Expiration automatique : le statut stocké ne doit jamais rester
          // "active" lorsque la date d'expiration est atteinte.
          if (
            subscription &&
            subscription.status === "active" &&
            subscription.expires_at <= now
          ) {
            await env.DB.batch([
              env.DB.prepare(
                `UPDATE client_subscriptions
                 SET status = 'expired', updated_at = ?
                 WHERE id = ? AND status = 'active' AND expires_at <= ?`
              ).bind(now, subscription.id, now),
              env.DB.prepare(
                `UPDATE client_auth_sessions
                 SET revoked = 1
                 WHERE client_id = ? AND revoked = 0`
              ).bind(clientId),
              env.DB.prepare(
                `UPDATE client_sessions
                 SET revoked = 1, disconnected_at = ?
                 WHERE client_id = ? AND revoked = 0`
              ).bind(now, clientId),
              env.DB.prepare(
                `INSERT INTO admin_logs (id, action, details, created_at)
                 VALUES (?, 'SUBSCRIPTION_EXPIRED', ?, ?)`
              ).bind(
                crypto.randomUUID(),
                `Subscription ${subscription.id} expired automatically for ${client.username}`,
                now
              ),
            ]);
            subscription.status = "expired";
            subscription.updated_at = now;
          }

          const lifetimeUsage = await env.DB.prepare(
            `SELECT upload_bytes, download_bytes, updated_at
             FROM client_usage_totals
             WHERE client_id = ?
             LIMIT 1`
          )
            .bind(clientId)
            .first();

          let subscriptionUsage = null;

          if (subscription) {
            subscriptionUsage = await env.DB.prepare(
              `SELECT upload_bytes, download_bytes, updated_at
               FROM client_subscription_usage
               WHERE subscription_id = ?
               LIMIT 1`
            )
              .bind(subscription.id)
              .first();
          }

          return json({
            status: "ok",
            client: {
              id: client.id,
              username: client.username,
              active: client.active === 1,
            },
            subscription,
            subscription_usage: subscriptionUsage,
            lifetime_usage: lifetimeUsage,
          });
        }

        // POST - CREATE OR RENEW SUBSCRIPTION
        if (request.method === "POST") {
          let body: {
            plan_name?: string;
            duration_days?: number;
            quota_bytes?: number;
          };

          try {
            body = await request.json();
          } catch {
            return json({ error: "Invalid JSON" }, 400);
          }

          const planName = body.plan_name?.trim();
          const durationDays = body.duration_days;
          const quotaBytes = body.quota_bytes;

          if (
            !planName ||
            planName.length > 60
          ) {
            return json({
              error: "Plan name must contain 1 to 60 characters",
            }, 400);
          }

          if (
            !Number.isSafeInteger(durationDays) ||
            durationDays! < 1 ||
            durationDays! > 3650
          ) {
            return json({
              error: "Duration must be between 1 and 3650 days",
            }, 400);
          }

          if (
            !Number.isSafeInteger(quotaBytes) ||
            quotaBytes! < 0
          ) {
            return json({
              error: "Quota must be a non-negative safe integer",
            }, 400);
          }

          const subscriptionId = crypto.randomUUID();
          const startsAt = now;
          const expiresAt = now + durationDays! * 86400;

          await env.DB.batch([
            env.DB.prepare(
              `UPDATE client_subscriptions
               SET status = 'expired',
                   updated_at = ?
               WHERE client_id = ?
                 AND status = 'active'`
            ).bind(now, clientId),

            env.DB.prepare(
              `INSERT INTO client_subscriptions (
                 id,
                 client_id,
                 plan_name,
                 status,
                 starts_at,
                 expires_at,
                 quota_bytes,
                 created_at,
                 updated_at
               )
               VALUES (?, ?, ?, 'active', ?, ?, ?, ?, ?)`
            ).bind(
              subscriptionId,
              clientId,
              planName,
              startsAt,
              expiresAt,
              quotaBytes,
              now,
              now
            ),

            env.DB.prepare(
              `INSERT INTO client_subscription_usage (
                 subscription_id,
                 client_id,
                 upload_bytes,
                 download_bytes,
                 updated_at
               )
               VALUES (?, ?, 0, 0, ?)`
            ).bind(subscriptionId, clientId, now),

            env.DB.prepare(
              `INSERT INTO admin_logs (
                 id,
                 action,
                 details,
                 created_at
               )
               VALUES (?, ?, ?, ?)`
            ).bind(
              crypto.randomUUID(),
              "SUBSCRIPTION_CREATED",
              `Subscription ${subscriptionId} created for ${client.username}; plan=${planName}; duration=${durationDays} days; quota=${quotaBytes} bytes`,
              now
            ),
          ]);

          return json({
            status: "created",
            subscription: {
              id: subscriptionId,
              client_id: clientId,
              plan_name: planName,
              status: "active",
              starts_at: startsAt,
              expires_at: expiresAt,
              quota_bytes: quotaBytes,
            },
            message: "Subscription created and usage period initialized",
          }, 201);
        }

        // PATCH - SUSPEND OR CANCEL SUBSCRIPTION
        if (request.method === "PATCH") {
          let body: {
            status?: string;
          };

          try {
            body = await request.json();
          } catch {
            return json({ error: "Invalid JSON" }, 400);
          }

          if (
            body.status !== "suspended" &&
            body.status !== "cancelled"
          ) {
            return json({
              error: "Status must be suspended or cancelled",
            }, 400);
          }

          const activeSubscription = await env.DB.prepare(
            `SELECT id
             FROM client_subscriptions
             WHERE client_id = ?
               AND status = 'active'
             LIMIT 1`
          )
            .bind(clientId)
            .first<{ id: string }>();

          if (!activeSubscription) {
            return json({
              error: "No active subscription found for this client",
            }, 404);
          }

          const subscriptionId = activeSubscription.id;

          const results = await env.DB.batch([
            env.DB.prepare(
              `UPDATE client_subscriptions
               SET status = ?,
                   updated_at = ?
               WHERE id = ?
                 AND status = 'active'`
            ).bind(body.status, now, subscriptionId),

            env.DB.prepare(
              `UPDATE client_auth_sessions
               SET revoked = 1
               WHERE client_id = ?
                 AND revoked = 0
                 AND EXISTS (
                   SELECT 1
                   FROM client_subscriptions
                   WHERE id = ?
                     AND status = ?
                     AND updated_at = ?
                 )`
            ).bind(clientId, subscriptionId, body.status, now),

            env.DB.prepare(
              `UPDATE client_sessions
               SET revoked = 1,
                   disconnected_at = ?
               WHERE client_id = ?
                 AND revoked = 0
                 AND EXISTS (
                   SELECT 1
                   FROM client_subscriptions
                   WHERE id = ?
                     AND status = ?
                     AND updated_at = ?
                 )`
            ).bind(now, clientId, subscriptionId, body.status, now),

            env.DB.prepare(
              `INSERT INTO admin_logs (
                 id,
                 action,
                 details,
                 created_at
               )
               SELECT ?, ?, ?, ?
               WHERE EXISTS (
                 SELECT 1
                 FROM client_subscriptions
                 WHERE id = ?
                   AND status = ?
                   AND updated_at = ?
               )`
            ).bind(
              crypto.randomUUID(),
              body.status === "suspended"
                ? "SUBSCRIPTION_SUSPENDED"
                : "SUBSCRIPTION_CANCELLED",
              `Subscription ${body.status} for ${client.username}`,
              now,
              subscriptionId,
              body.status,
              now
            ),
          ]);

          if (results[0].meta.changes === 0) {
            return json({
              error: "Subscription changed or is no longer active",
            }, 409);
          }

          return json({
            status: body.status,
            client_id: clientId,
            subscription_id: subscriptionId,
            revoked_auth_sessions: results[1].meta.changes,
            revoked_vpn_sessions: results[2].meta.changes,
          });
        }
      } catch (error) {
        console.error("SUBSCRIPTION_MANAGEMENT_ERROR:", error);

        return json({
          error: "Subscription operation failed",
        }, 500);
      }
    }

    // STATIC ADMIN PANEL ASSETS
    if (
      request.method === "GET" ||
      request.method === "HEAD"
    ) {
      if (
        url.pathname !== "/health" &&
        !url.pathname.startsWith("/admin/")
      ) {
        return env.ASSETS.fetch(request);
      }
    }

    return json({ error: "Route not found" }, 404);
  },
};
