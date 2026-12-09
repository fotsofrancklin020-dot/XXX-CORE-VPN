# UDP Custom profile model

This package currently provides an isolated configuration/profile layer and a Hysteria v2 UDP transport adapter. It validates server host, single/list/range ports, credentials, SNI and TLS policy. The protected packet-connection factory applies Android `VpnService.protect(fd)`; the UDP-hop factory delegates port rotation to Hysteria's UDP-hop transport.

## Compatibility boundary

This package does **not** yet implement the HTTP Custom proprietary `.hc` decoder, verified HTTP Custom credential serialization, verified HTTP Custom wire handshake, SOCKS5 TCP/UDP forwarding, TUN forwarding or server routing.

The Android app still starts the separate `xxx-core-udp` engine, which expects a server-issued token and the `xcore-udp/1` protocol. It does not call this package. Shared use of QUIC does not make these protocols compatible. Never pass UDP Custom username/password as the existing XXX-CORE session token or invent a Hysteria `Auth` value.

A profile accepted by this package is syntactically valid only; it is not proof that the remote endpoint supports this Hysteria adapter or HTTP Custom UDP Custom.

## Profile fields

- `Server`: hostname, IPv4 or bracketed IPv6 address.
- `Ports`: one port, comma-separated ports, or inclusive port ranges.
- `Username` / `Password`: required profile credentials. Their mapping to the target server authentication contract is unverified.
- `SNI`: optional TLS server name.
- `AutoSNI`: use the configured server host when SNI is empty.
- `AllowInsecure`: explicit opt-in to skip TLS certificate verification.
- Additional tuning fields are parsed/validated where supported by the profile model; their runtime semantics are not yet mapped to the reference implementation.

## Current transport status

- Protected UDP socket creation: implemented and unit-tested.
- UDP port hopping: adapter implemented using Hysteria's UDP-hop transport; unit tests cover factory construction. This does not prove compatibility with the reference server.
- Hysteria client creation: requires an externally supplied, verified authentication string. No HTTP Custom username/password conversion is implemented.
- Android gomobile/TUN integration: not implemented for this adapter.

## Required next stages

1. Obtain a legitimate protocol specification or controlled compatible server/test account to establish ALPN, handshake, credential serialization and packet semantics.
2. Implement and test the authentication adapter without logging credentials.
3. Implement SOCKS5 TCP/UDP relay and deterministic relay tests.
4. Implement the TUN-to-relay bridge, protected Android sockets, routes and DNS handling.
5. Wire a separate UDP Custom engine into Android without reusing the `xxx-core-udp` token contract.
6. Report CONNECTED only after handshake, route installation, reachability and real bidirectional traffic have been verified.
