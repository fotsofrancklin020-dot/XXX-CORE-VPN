-- Add display metadata to ZIVUDP server profiles and one active app version setting.
ALTER TABLE zivpn_servers ADD COLUMN country_code TEXT NOT NULL DEFAULT 'UN';
ALTER TABLE zivpn_servers ADD COLUMN country_name TEXT NOT NULL DEFAULT 'Pays non défini';
ALTER TABLE zivpn_servers ADD COLUMN display_name TEXT NOT NULL DEFAULT '';
CREATE TABLE IF NOT EXISTS app_display_settings (
  setting_key TEXT PRIMARY KEY,
  setting_value TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO app_display_settings (setting_key, setting_value, updated_at)
VALUES ('app_name', 'XXX-CORE VPN', unixepoch()), ('app_version', '1.0.0', unixepoch());
