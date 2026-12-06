-- Isolated, short-lived, revocable read-only audit sessions.
-- This migration is additive and does not alter administrator or VPN client data.
CREATE TABLE IF NOT EXISTS admin_audit_sessions (
  id TEXT PRIMARY KEY,
  token_hash TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  revoked INTEGER NOT NULL DEFAULT 0 CHECK (revoked IN (0, 1))
);

CREATE INDEX IF NOT EXISTS idx_admin_audit_sessions_expiry
  ON admin_audit_sessions(revoked, expires_at);
