# UDP Custom profile model

This package is the first isolated profile/configuration layer for the UDP Custom
integration. It validates server names/IP addresses, Hysteria-style port lists
and inclusive port ranges, credentials, SNI and port-hopping interval settings.

## Important compatibility boundary

This package does **not** implement the HTTP Custom proprietary profile format,
Hysteria's authentication handshake, QUIC transport, TUN forwarding or server
routing. The existing `engine/client` still speaks the separate
`xcore-udp/1` protocol and requires a server implementing that protocol.

A profile that validates here is not proof that its remote endpoint speaks
Hysteria or HTTP Custom UDP Custom. Do not pass its username/password as the
existing XXX-CORE session token.

## Profile fields

- `Server`: hostname, IPv4 or IPv6 address.
- `Ports`: single port, comma-separated ports, or inclusive ranges.
- `Username` / `Password`: remote UDP Custom account credentials.
- `SNI`: optional TLS server name.
- `AutoSNI`: use the configured server host when SNI is empty.
- `AllowInsecure`: explicit opt-in; a future TLS client must honor this only
  when enabled by the user.
- `HopInterval`: optional port-hopping interval.

The next integration stage must establish the exact HTTP Custom 8.0.22 wire
configuration and select a compatible Hysteria client/server implementation
before this model is connected to Android's TUN interface.
