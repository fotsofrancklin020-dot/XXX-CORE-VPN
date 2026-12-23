-- CLOUDFLARE-X-UI / ZIVPN
-- Migration 0005: stockage independant des comptes ZIVPN.
-- Additive only: aucune cle etrangere vers clients ou abonnements XXX-CORE.
-- Le moteur UDP n'applique pas encore ces restrictions a cette etape.

CREATE TABLE IF NOT EXISTS zivpn_accounts (
    id TEXT PRIMARY KEY,
    username TEXT NOT NULL COLLATE NOCASE UNIQUE,
    password_hash TEXT NOT NULL,
    expires_at INTEGER NOT NULL,
    quota_bytes INTEGER NOT NULL DEFAULT 0 CHECK (quota_bytes >= 0),
    upload_bytes INTEGER NOT NULL DEFAULT 0 CHECK (upload_bytes >= 0),
    download_bytes INTEGER NOT NULL DEFAULT 0 CHECK (download_bytes >= 0),
    status TEXT NOT NULL DEFAULT 'active'
        CHECK (status IN ('active', 'suspended', 'disabled')),
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_zivpn_accounts_status_expiry
ON zivpn_accounts(status, expires_at);

CREATE INDEX IF NOT EXISTS idx_zivpn_accounts_username
ON zivpn_accounts(username COLLATE NOCASE);
