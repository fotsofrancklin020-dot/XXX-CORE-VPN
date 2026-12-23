-- ZIVPN engine credential storage.
-- Keep password_hash for application-side authentication/auditing.
-- Store the engine password only as AES-256-GCM ciphertext; the key lives
-- exclusively in the Cloudflare Worker secret ZIVPN_SYNC_ENCRYPTION_KEY.
ALTER TABLE zivpn_accounts ADD COLUMN password_ciphertext TEXT;
