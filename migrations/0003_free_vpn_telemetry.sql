-- XXX-CORE VPN - FRANKDEV BUILD
-- Migration 0003: isolated FREE VPN telemetry.
-- Does not modify client accounts, subscriptions, quotas or admin roles.
CREATE TABLE IF NOT EXISTS free_vpn_sessions (
    session_id TEXT PRIMARY KEY,
    profile_id TEXT NOT NULL,
    profile_name TEXT NOT NULL,
    username TEXT,
    server_address TEXT NOT NULL,
    protocol TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('connected', 'disconnected')),
    connected_at INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL,
    disconnected_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_free_vpn_sessions_profile ON free_vpn_sessions(profile_id, last_seen_at DESC);
CREATE INDEX IF NOT EXISTS idx_free_vpn_sessions_status ON free_vpn_sessions(status, last_seen_at DESC);
-- Store only a one-way IP hash for basic event rate limiting.
CREATE TABLE IF NOT EXISTS free_vpn_event_limits (
    ip_hash TEXT PRIMARY KEY,
    window_started_at INTEGER NOT NULL,
    event_count INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_free_vpn_event_limits_updated ON free_vpn_event_limits(updated_at);
