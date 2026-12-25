import test from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";

globalThis.crypto ??= webcrypto;
const { default: worker } = await import("../index.ts");

const now = Math.floor(Date.now() / 1000);
const token = "a".repeat(64);
const keyBytes = new Uint8Array(32).fill(7);
const encryptionKey = Buffer.from(keyBytes).toString("base64");

function b64(bytes) { return Buffer.from(bytes).toString("base64"); }

async function encryptPassword(password) {
  const iv = webcrypto.getRandomValues(new Uint8Array(12));
  const key = await webcrypto.subtle.importKey("raw", keyBytes, { name: "AES-GCM" }, false, ["encrypt"]);
  const encrypted = new Uint8Array(await webcrypto.subtle.encrypt(
    { name: "AES-GCM", iv, tagLength: 128 }, key, new TextEncoder().encode(password)
  ));
  return `v1.${b64(iv)}.${b64(encrypted)}`;
}

class MockD1 {
  constructor({ session = null, subscription = null, servers = [], adminSession = null } = {}) {
    Object.assign(this, { session, subscription, servers, adminSession });
    this.queries = [];
  }
  prepare(sql) {
    const db = this;
    return {
      values: [],
      bind(...values) { this.values = values; return this; },
      async first() {
        db.queries.push({ sql, values: this.values });
        if (sql.includes("FROM client_auth_sessions s")) return db.session;
        if (sql.includes("FROM zivpn_servers WHERE id = ?")) return db.servers[0] || null;
        if (sql.includes("FROM client_subscriptions")) return db.subscription;
        if (sql.includes("FROM admin_sessions")) return db.adminSession;
        return null;
      },
      async all() {
        db.queries.push({ sql, values: this.values });
        return sql.includes("FROM zivpn_servers") ? { results: db.servers } : { results: [] };
      },
      async run() {
        db.queries.push({ sql, values: this.values });
        return { meta: { changes: 1 } };
      },
    };
  }
}

function makeEnv(options = {}) {
  return {
    DB: new MockD1(options),
    ASSETS: { fetch: async () => new Response("assets") },
    XXXCORE_ADMIN_SECRET: "configured-admin-secret",
    ZIVPN_SYNC_ENCRYPTION_KEY: encryptionKey,
  };
}

function clientRequest(auth = `Bearer ${token}`) {
  return new Request("https://worker.test/client/zivpn/servers", {
    method: "POST",
    headers: auth === null ? {} : { Authorization: auth },
  });
}

test("client catalogue rejects missing bearer token", async () => {
  assert.equal((await worker.fetch(clientRequest(null), makeEnv())).status, 401);
});

test("client catalogue rejects malformed bearer token", async () => {
  assert.equal((await worker.fetch(clientRequest("Bearer invalid"), makeEnv())).status, 401);
});

test("client catalogue fails closed without encryption key", async () => {
  const runtime = makeEnv();
  delete runtime.ZIVPN_SYNC_ENCRYPTION_KEY;
  assert.equal((await worker.fetch(clientRequest(), runtime)).status, 503);
});

test("client catalogue rejects expired session", async () => {
  const runtime = makeEnv({ session: {
    session_id: "s1", client_id: "c1", expires_at: now - 1, revoked: 0, username: "client", active: 1,
  } });
  assert.equal((await worker.fetch(clientRequest(), runtime)).status, 401);
});

test("client catalogue rejects revoked session", async () => {
  const runtime = makeEnv({ session: {
    session_id: "s1", client_id: "c1", expires_at: now + 3600, revoked: 1, username: "client", active: 1,
  } });
  assert.equal((await worker.fetch(clientRequest(), runtime)).status, 401);
});

test("client catalogue rejects disabled client account", async () => {
  const runtime = makeEnv({ session: {
    session_id: "s1", client_id: "c1", expires_at: now + 3600, revoked: 0, username: "client", active: 0,
  } });
  assert.equal((await worker.fetch(clientRequest(), runtime)).status, 403);
});

test("client catalogue rejects missing active subscription", async () => {
  const runtime = makeEnv({
    session: { session_id: "s1", client_id: "c1", expires_at: now + 3600, revoked: 0, username: "client", active: 1 },
    subscription: null,
  });
  assert.equal((await worker.fetch(clientRequest(), runtime)).status, 403);
});

test("legacy authenticated client catalog returns metadata without UDP credentials", async () => {
  const runtime = makeEnv({
    session: { session_id: "s1", client_id: "c1", expires_at: now + 3600, revoked: 0, username: "client", active: 1 },
    subscription: { id: "sub1" },
    servers: [{
      id: "server1", provider: "Test provider", host: "192.0.2.10", udp_port: 6000,
      udp_port_range: "6000-6010", udp_password_ciphertext: await encryptPassword("test-zivpn-password"),
      country_code: "CM", country_name: "Cameroun", display_name: "ZIVUDP Cameroun", expires_at: now + 86400,
    }],
  });
  const response = await worker.fetch(clientRequest(), runtime);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("Cache-Control"), "no-store");
  assert.equal(body.count, 1);
  assert.equal("password" in body.servers[0], false);
  assert.equal("host" in body.servers[0], false);
  assert.equal("port_range" in body.servers[0], false);
  assert.equal(body.servers[0].country_code, "CM");
  assert.equal(body.servers[0].country_name, "Cameroun");
  assert.equal(body.servers[0].display_name, "ZIVUDP Cameroun");
  assert.ok(runtime.DB.queries.some(({ sql }) => sql.includes("status = 'active' AND expires_at > ?")));
});


test("public ZIVUDP catalog is readable without login and omits network credentials", async () => {
  const runtime = makeEnv({ servers: [{
    id: "123e4567-e89b-42d3-a456-426614174000", provider: "Public test", host: "192.0.2.10",
    udp_port: 6000, udp_port_range: "6000-6010",
    udp_password_ciphertext: "ciphertext-must-not-leak", country_code: "CM",
    country_name: "Cameroun", display_name: "ZIVUDP Cameroun", access_level: "FREE",
    expires_at: now + 86400, status: "active",
  }] });
  const response = await worker.fetch(new Request("https://worker.test/public/zivpn/servers"), runtime);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.count, 1);
  assert.equal(body.servers[0].access_level, "FREE");
  assert.equal(body.servers[0].country_code, "CM");
  assert.equal("host" in body.servers[0], false);
  assert.equal("port" in body.servers[0], false);
  assert.equal("port_range" in body.servers[0], false);
  assert.equal("password" in body.servers[0], false);
  assert.equal(JSON.stringify(body).includes("192.0.2.10"), false);
});

test("anonymous visitor can fetch credentials for an active FREE server only at connect time", async () => {
  const runtime = makeEnv({ servers: [{
    id: "123e4567-e89b-42d3-a456-426614174000", provider: "Free test", host: "192.0.2.10",
    udp_port: 6000, udp_port_range: "6000-6010",
    udp_password_ciphertext: await encryptPassword("free-secret"), country_code: "CM",
    country_name: "Cameroun", display_name: "ZIVUDP FREE", access_level: "FREE",
    expires_at: now + 86400, status: "active",
  }] });
  const response = await worker.fetch(new Request("https://worker.test/public/zivpn/connect", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ server_id: "123e4567-e89b-42d3-a456-426614174000" }),
  }), runtime);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.server.password, "free-secret");
  assert.equal(body.server.host, "192.0.2.10");
  assert.equal(body.server.port, 6000);
  assert.equal(body.server.port_range, "6000-6010");
});

test("anonymous visitor cannot fetch credentials for PREMIUM server", async () => {
  const runtime = makeEnv({ servers: [{
    id: "123e4567-e89b-42d3-a456-426614174000", provider: "Premium test", host: "192.0.2.11",
    udp_port: 6000, udp_port_range: "6000-6010",
    udp_password_ciphertext: await encryptPassword("premium-secret"), country_code: "FR",
    country_name: "France", display_name: "ZIVUDP PREMIUM", access_level: "PREMIUM",
    expires_at: now + 86400, status: "active",
  }] });
  const response = await worker.fetch(new Request("https://worker.test/public/zivpn/connect", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ server_id: "123e4567-e89b-42d3-a456-426614174000" }),
  }), runtime);
  assert.equal(response.status, 403);
});


test("active PREMIUM subscriber can fetch credentials for PREMIUM server", async () => {
  const digest = await webcrypto.subtle.digest("SHA-256", new TextEncoder().encode(token));
  const tokenHash = Array.from(new Uint8Array(digest)).map(byte => byte.toString(16).padStart(2, "0")).join("");
  const runtime = makeEnv({
    session: { session_id: "s-premium", client_id: "c-premium", expires_at: now + 3600, revoked: 0, active: 1 },
    subscription: { id: "sub-premium", plan_name: "Premium" },
    servers: [{
      id: "123e4567-e89b-42d3-a456-426614174000", provider: "Premium test", host: "192.0.2.11",
      udp_port: 6000, udp_port_range: "6000-6010",
      udp_password_ciphertext: await encryptPassword("premium-secret"), country_code: "FR",
      country_name: "France", display_name: "ZIVUDP PREMIUM", access_level: "PREMIUM",
      expires_at: now + 86400, status: "active",
    }],
  });
  const originalPrepare = runtime.DB.prepare.bind(runtime.DB);
  runtime.DB.prepare = (sql) => {
    const statement = originalPrepare(sql);
    const originalFirst = statement.first.bind(statement);
    statement.first = async () => {
      if (sql.includes("FROM client_auth_sessions s")) return {
        session_id: "s-premium", client_id: "c-premium", expires_at: now + 3600, revoked: 0, active: 1,
      };
      if (sql.includes("FROM client_subscriptions")) return { id: "sub-premium", plan_name: "Premium" };
      return originalFirst();
    };
    return statement;
  };
  const response = await worker.fetch(new Request("https://worker.test/public/zivpn/connect", {
    method: "POST",
    headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
    body: JSON.stringify({ server_id: "123e4567-e89b-42d3-a456-426614174000" }),
  }), runtime);
  const body = await response.json();
  assert.equal(tokenHash.length, 64);
  assert.equal(response.status, 200);
  assert.equal(body.server.password, "premium-secret");
});

test("active FREE subscriber cannot fetch credentials for PREMIUM server", async () => {
  const runtime = makeEnv({
    session: { session_id: "s-free", client_id: "c-free", expires_at: now + 3600, revoked: 0, active: 1 },
    subscription: { id: "sub-free", plan_name: "FREE" },
    servers: [{
      id: "123e4567-e89b-42d3-a456-426614174000", provider: "Premium test", host: "192.0.2.11",
      udp_port: 6000, udp_port_range: "6000-6010",
      udp_password_ciphertext: await encryptPassword("premium-secret"), country_code: "FR",
      country_name: "France", display_name: "ZIVUDP PREMIUM", access_level: "PREMIUM",
      expires_at: now + 86400, status: "active",
    }],
  });
  const response = await worker.fetch(new Request("https://worker.test/public/zivpn/connect", {
    method: "POST", headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
    body: JSON.stringify({ server_id: "123e4567-e89b-42d3-a456-426614174000" }),
  }), runtime);
  assert.equal(response.status, 403);
});

test("admin catalogue requires configured admin secret", async () => {
  const runtime = makeEnv();
  delete runtime.XXXCORE_ADMIN_SECRET;
  const response = await worker.fetch(new Request("https://worker.test/admin/zivpn/servers"), runtime);
  assert.equal(response.status, 503);
});

test("admin catalogue rejects missing admin session", async () => {
  const response = await worker.fetch(new Request("https://worker.test/admin/zivpn/servers", {
    headers: { Authorization: `Bearer ${token}` },
  }), makeEnv());
  assert.equal(response.status, 403);
});

test("private sync endpoint requires configured sync token", async () => {
  const runtime = makeEnv();
  delete runtime.ZIVPN_SYNC_TOKEN;
  const response = await worker.fetch(new Request("https://worker.test/internal/zivpn/sync"), runtime);
  assert.equal(response.status, 503);
});

test("private sync endpoint rejects incorrect sync token", async () => {
  const runtime = makeEnv();
  runtime.ZIVPN_SYNC_TOKEN = "expected-secret";
  const response = await worker.fetch(new Request("https://worker.test/internal/zivpn/sync", {
    headers: { Authorization: "Bearer incorrect-secret" },
  }), runtime);
  assert.equal(response.status, 401);
});


test("admin ZIVPN key diagnostic rejects missing admin session", async () => {
  const response = await worker.fetch(new Request("https://worker.test/admin/zivpn/encryption-key-status"), makeEnv());
  assert.equal(response.status, 403);
});

test("admin ZIVPN key diagnostic validates a canonical 32-byte AES key without exposing it", async () => {
  const runtime = makeEnv({
    adminSession: { id: "admin-session-1" },
  });
  const adminToken = "b".repeat(64);
  const adminHash = await webcrypto.subtle.digest("SHA-256", new TextEncoder().encode(adminToken));
  const adminHashHex = Array.from(new Uint8Array(adminHash)).map(byte => byte.toString(16).padStart(2, "0")).join("");
  runtime.DB.adminSession = { id: "admin-session-1" };
  runtime.DB.prepare = ((original) => function(sql) {
    const statement = original.call(this, sql);
    const originalFirst = statement.first;
    statement.first = async function() {
      if (sql.includes("FROM admin_sessions")) return runtime.DB.adminSession;
      return originalFirst.call(this);
    };
    return statement;
  })(runtime.DB.prepare);
  const response = await worker.fetch(new Request("https://worker.test/admin/zivpn/encryption-key-status", {
    headers: { Authorization: `Bearer ${adminToken}` },
  }), runtime);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.deepEqual(body, {
    status: "valid",
    configured: true,
    base64_valid: true,
    decoded_bytes: 32,
    aes_256_gcm_importable: true,
    reason: null,
  });
  assert.equal(JSON.stringify(body).includes(encryptionKey), false);
  assert.equal(adminHashHex.length, 64);
});

test("admin ZIVPN key diagnostic reports invalid Base64 without returning secret", async () => {
  const runtime = makeEnv({ adminSession: { id: "admin-session-1" } });
  runtime.ZIVPN_SYNC_ENCRYPTION_KEY = "not-base64!";
  const adminToken = "c".repeat(64);
  runtime.DB.prepare = ((original) => function(sql) {
    const statement = original.call(this, sql);
    const originalFirst = statement.first;
    statement.first = async function() {
      if (sql.includes("FROM admin_sessions")) return runtime.DB.adminSession;
      return originalFirst.call(this);
    };
    return statement;
  })(runtime.DB.prepare);
  const response = await worker.fetch(new Request("https://worker.test/admin/zivpn/encryption-key-status", {
    headers: { Authorization: `Bearer ${adminToken}` },
  }), runtime);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.status, "invalid");
  assert.equal(body.reason, "invalid_base64_format");
  assert.equal(JSON.stringify(body).includes("not-base64!"), false);
});

test("public app display settings returns safe defaults when no values are stored", async () => {
  const response = await worker.fetch(new Request("https://worker.test/client/app-settings"), makeEnv());
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.app_name, "XXX-CORE VPN");
  assert.equal(body.app_version, "1.0.0");
});
