-- Manually managed SSH-provider-backed ZIVPN UDP endpoints.
-- UDP passwords are encrypted with the existing Worker-only ZIVPN AES key.
CREATE TABLE IF NOT EXISTS zivpn_servers (
  id TEXT PRIMARY KEY,
  provider TEXT NOT NULL,
  host TEXT NOT NULL,
  udp_port INTEGER NOT NULL CHECK (udp_port BETWEEN 1 AND 65535),
  udp_password_ciphertext TEXT NOT NULL,
  expires_at INTEGER NOT NULL,
  status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'suspended', 'disabled')),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_zivpn_servers_status_expiry ON zivpn_servers(status, expires_at);
