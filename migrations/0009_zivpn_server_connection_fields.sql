-- Add the externally reachable UDP port/range for ZIVPN server profiles.
-- Legacy records without a range continue to use their single udp_port value.
ALTER TABLE zivpn_servers ADD COLUMN udp_port_range TEXT;
