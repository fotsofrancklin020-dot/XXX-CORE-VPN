-- Each ZIVUDP server is explicitly FREE (default) or PREMIUM.
ALTER TABLE zivpn_servers ADD COLUMN access_level TEXT NOT NULL DEFAULT 'FREE' CHECK (access_level IN ('FREE', 'PREMIUM'));
