
-- XXX-CORE VPN
-- FRANKDEV BUILD
-- Migration 0002 : approbation manuelle des inscriptions
-- Migration additive : aucune donnée existante n'est supprimée.

CREATE TABLE IF NOT EXISTS client_registration_requests (
    id TEXT PRIMARY KEY,
    username TEXT NOT NULL COLLATE NOCASE,
    password_hash TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending', 'approved', 'rejected')),
    created_at INTEGER NOT NULL,
    reviewed_at INTEGER,
    reviewed_by TEXT
);

CREATE UNIQUE INDEX IF NOT EXISTS
idx_registration_pending_username
ON client_registration_requests(username)
WHERE status = 'pending';

CREATE INDEX IF NOT EXISTS
idx_registration_requests_status
ON client_registration_requests(status, created_at);
