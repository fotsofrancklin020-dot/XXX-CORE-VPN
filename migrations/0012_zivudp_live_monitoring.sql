-- Persistent monitoring and pausable enabled-time accounting for ZIVUDP servers.
-- Traffic and connection counters remain unknown until a trusted server agent reports them.
ALTER TABLE zivpn_servers ADD COLUMN enabled_time_seconds INTEGER NOT NULL DEFAULT 0 CHECK (enabled_time_seconds >= 0);
ALTER TABLE zivpn_servers ADD COLUMN enabled_since INTEGER;
ALTER TABLE zivpn_servers ADD COLUMN total_connections INTEGER;
ALTER TABLE zivpn_servers ADD COLUMN upload_bytes INTEGER;
ALTER TABLE zivpn_servers ADD COLUMN download_bytes INTEGER;
ALTER TABLE zivpn_servers ADD COLUMN active_users INTEGER;
ALTER TABLE zivpn_servers ADD COLUMN last_metrics_at INTEGER;
ALTER TABLE zivpn_servers ADD COLUMN health_status TEXT NOT NULL DEFAULT 'unknown'
  CHECK (health_status IN ('unknown', 'online', 'offline'));
-- Existing active servers begin accumulating enabled time from migration application.
UPDATE zivpn_servers
SET enabled_since = unixepoch()
WHERE status = 'active' AND enabled_since IS NULL;
