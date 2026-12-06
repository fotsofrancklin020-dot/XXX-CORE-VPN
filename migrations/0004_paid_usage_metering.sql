-- XXX-CORE VPN - FRANKDEV BUILD
-- Migration 0004: idempotent paid VPN usage ingestion.
-- Safe additive migration: does not modify existing customer or quota values.

CREATE TABLE IF NOT EXISTS client_usage_events (
    id TEXT PRIMARY KEY,
    client_id TEXT NOT NULL,
    subscription_id TEXT NOT NULL,
    session_id TEXT NOT NULL,
    sequence INTEGER NOT NULL CHECK (sequence > 0),
    upload_bytes INTEGER NOT NULL CHECK (upload_bytes >= 0),
    download_bytes INTEGER NOT NULL CHECK (download_bytes >= 0),
    protocol TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    UNIQUE(client_id, session_id, sequence),
    FOREIGN KEY (client_id) REFERENCES clients(id) ON DELETE CASCADE,
    FOREIGN KEY (subscription_id) REFERENCES client_subscriptions(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_client_usage_events_subscription
ON client_usage_events(subscription_id, created_at);

CREATE INDEX IF NOT EXISTS idx_client_usage_events_client
ON client_usage_events(client_id, created_at);

CREATE TRIGGER IF NOT EXISTS trg_client_usage_events_apply
AFTER INSERT ON client_usage_events
BEGIN
    INSERT INTO client_subscription_usage
        (subscription_id, client_id, upload_bytes, download_bytes, updated_at)
    VALUES
        (NEW.subscription_id, NEW.client_id, NEW.upload_bytes, NEW.download_bytes, NEW.created_at)
    ON CONFLICT(subscription_id) DO UPDATE SET
        upload_bytes = client_subscription_usage.upload_bytes + NEW.upload_bytes,
        download_bytes = client_subscription_usage.download_bytes + NEW.download_bytes,
        updated_at = NEW.created_at;

    INSERT INTO client_usage_totals
        (client_id, upload_bytes, download_bytes, updated_at)
    VALUES
        (NEW.client_id, NEW.upload_bytes, NEW.download_bytes, NEW.created_at)
    ON CONFLICT(client_id) DO UPDATE SET
        upload_bytes = client_usage_totals.upload_bytes + NEW.upload_bytes,
        download_bytes = client_usage_totals.download_bytes + NEW.download_bytes,
        updated_at = NEW.created_at;
END;
