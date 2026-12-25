-- Client-reported ZIVUDP traffic, separated by app installation and tunnel session.
-- Cumulative session counters are idempotent: triggers add only positive deltas.
CREATE TABLE zivpn_traffic_sessions (
  server_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  session_id TEXT NOT NULL,
  upload_bytes INTEGER NOT NULL DEFAULT 0 CHECK (upload_bytes >= 0),
  download_bytes INTEGER NOT NULL DEFAULT 0 CHECK (download_bytes >= 0),
  last_seen_at INTEGER NOT NULL,
  PRIMARY KEY (server_id, device_id, session_id),
  FOREIGN KEY (server_id) REFERENCES zivpn_servers(id) ON DELETE CASCADE
);
CREATE INDEX idx_zivpn_traffic_sessions_server
  ON zivpn_traffic_sessions(server_id, last_seen_at);
CREATE TRIGGER zivpn_traffic_sessions_insert_totals
AFTER INSERT ON zivpn_traffic_sessions
BEGIN
  UPDATE zivpn_servers
  SET upload_bytes = COALESCE(upload_bytes, 0) + NEW.upload_bytes,
      download_bytes = COALESCE(download_bytes, 0) + NEW.download_bytes,
      last_metrics_at = NEW.last_seen_at,
      health_status = 'online'
  WHERE id = NEW.server_id;
END;
CREATE TRIGGER zivpn_traffic_sessions_update_totals
AFTER UPDATE OF upload_bytes, download_bytes ON zivpn_traffic_sessions
WHEN NEW.upload_bytes > OLD.upload_bytes OR NEW.download_bytes > OLD.download_bytes
BEGIN
  UPDATE zivpn_servers
  SET upload_bytes = COALESCE(upload_bytes, 0) + MAX(NEW.upload_bytes - OLD.upload_bytes, 0),
      download_bytes = COALESCE(download_bytes, 0) + MAX(NEW.download_bytes - OLD.download_bytes, 0),
      last_metrics_at = NEW.last_seen_at,
      health_status = 'online'
  WHERE id = NEW.server_id;
END;
