# XXX-CORE UDP Engine

Native UDP VPN transport for XXX-CORE VPN.

Current implementation:
- QUIC v1 transport with TLS 1.3.
- Authenticated sessions.
- QUIC DATAGRAM carrying validated IPv4/IPv6 packets.
- TUN device abstraction and in-memory test device.
- Bidirectional TUN-to-QUIC client pump.

Important: the in-memory TUN and echo integration tests validate transport plumbing only. They do not establish an Android TUN or provide Internet routing. Production use still requires Android socket protection, a real Android TUN bridge, and a reachable Linux server with TUN forwarding/NAT.
