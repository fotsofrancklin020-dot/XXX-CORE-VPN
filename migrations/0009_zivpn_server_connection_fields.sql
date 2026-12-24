-- Add the connection parameters commonly supplied for ZIVPN UDP accounts.
-- Existing single-port records remain valid; an empty obfs value means none was supplied.
ALTER TABLE zivpn_servers ADD COLUMN udp_port_range TEXT;
ALTER TABLE zivpn_servers ADD COLUMN obfs_password_ciphertext TEXT;
