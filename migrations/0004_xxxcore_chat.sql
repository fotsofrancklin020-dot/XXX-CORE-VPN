-- XXX-CORE CHAT - isolated accounts and private conversations
-- Additive only. Does not touch VPN clients, subscriptions, FREE profiles or admin roles.
CREATE TABLE IF NOT EXISTS chat_users (
 id TEXT PRIMARY KEY,
 username TEXT NOT NULL COLLATE NOCASE UNIQUE,
 password_hash TEXT NOT NULL,
 status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active','suspended')),
 created_at INTEGER NOT NULL,
 updated_at INTEGER NOT NULL,
 last_seen_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_chat_users_status_username ON chat_users(status, username);
CREATE TABLE IF NOT EXISTS chat_sessions (
 id TEXT PRIMARY KEY,
 user_id TEXT NOT NULL,
 token_hash TEXT NOT NULL UNIQUE,
 created_at INTEGER NOT NULL,
 last_seen_at INTEGER NOT NULL,
 expires_at INTEGER NOT NULL,
 revoked INTEGER NOT NULL DEFAULT 0 CHECK (revoked IN (0,1)),
 FOREIGN KEY (user_id) REFERENCES chat_users(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_chat_sessions_user ON chat_sessions(user_id, revoked, expires_at);
CREATE INDEX IF NOT EXISTS idx_chat_sessions_expiry ON chat_sessions(revoked, expires_at);
CREATE TABLE IF NOT EXISTS chat_conversations (
 id TEXT PRIMARY KEY,
 user_a_id TEXT,
 user_b_id TEXT,
 admin_user_id TEXT UNIQUE,
 created_at INTEGER NOT NULL,
 updated_at INTEGER NOT NULL,
 last_message_at INTEGER NOT NULL DEFAULT 0,
 CHECK (
  (admin_user_id IS NOT NULL AND user_a_id IS NULL AND user_b_id IS NULL)
  OR
  (admin_user_id IS NULL AND user_a_id IS NOT NULL AND user_b_id IS NOT NULL AND user_a_id < user_b_id)
 ),
 FOREIGN KEY (user_a_id) REFERENCES chat_users(id) ON DELETE CASCADE,
 FOREIGN KEY (user_b_id) REFERENCES chat_users(id) ON DELETE CASCADE,
 FOREIGN KEY (admin_user_id) REFERENCES chat_users(id) ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_chat_conversations_pair ON chat_conversations(user_a_id, user_b_id) WHERE admin_user_id IS NULL;
CREATE INDEX IF NOT EXISTS idx_chat_conversations_user_a ON chat_conversations(user_a_id, last_message_at DESC);
CREATE INDEX IF NOT EXISTS idx_chat_conversations_user_b ON chat_conversations(user_b_id, last_message_at DESC);
CREATE TABLE IF NOT EXISTS chat_messages (
 id TEXT PRIMARY KEY,
 conversation_id TEXT NOT NULL,
 sender_role TEXT NOT NULL CHECK (sender_role IN ('user','admin')),
 sender_user_id TEXT,
 sender_username TEXT NOT NULL,
 body TEXT NOT NULL CHECK (length(body) BETWEEN 1 AND 4000),
 created_at INTEGER NOT NULL,
 CHECK ((sender_role = 'user' AND sender_user_id IS NOT NULL) OR (sender_role = 'admin' AND sender_user_id IS NULL)),
 FOREIGN KEY (conversation_id) REFERENCES chat_conversations(id) ON DELETE CASCADE,
 FOREIGN KEY (sender_user_id) REFERENCES chat_users(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_chat_messages_conversation ON chat_messages(conversation_id, created_at DESC, id DESC);
