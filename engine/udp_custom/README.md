# UDP Custom profile model

This package currently provides an isolated configuration and validation layer
for the UDP Custom integration. It validates a server hostname/IP, a UDP port,
comma-separated ports or inclusive port ranges, account credentials, SNI,
Auto SNI and the explicit insecure-TLS option.

## Compatibility boundary

This package does **not** yet implement the HTTP Custom proprietary profile
format, the reference app's authentication serialization, a verified
Hysteria wire handshake, SOCKS5 TCP/UDP forwarding, TUN forwarding or server
routing.

The existing `engine/client` speaks a separate `xcore-udp/1` protocol. A
shared use of QUIC does not make it compatible with HTTP Custom UDP Custom.
Never pass UDP Custom username/password as the existing XXX-CORE session
token.

A profile accepted by this package is only syntactically valid; it is not
proof that the remote endpoint supports this project's Hysteria adapter or
HTTP Custom UDP Custom.

## Profile fields

- `Server`: hostname, IPv4 or IPv6 address.
- `Ports`: one port, comma-separated ports, or inclusive port ranges.
- `Username` / `Password`: required account credentials. Their mapping to
  the reference server's authentication contract is not yet verified.
- `SNI`: optional TLS server name.
- `AutoSNI`: use the configured server host when SNI is empty.
- `AllowInsecure`: explicit opt-in to skip TLS certificate verification.

## Current transport limitation

The current Hysteria adapter accepts exactly one UDP port. It deliberately
rejects multiple ports and ranges rather than pretending port hopping works.
A dedicated, tested port-hopping transport and the exact reference
authentication contract are still required before Android integration.

## Required next stages

1. Decode/import the actual `.hc` profile format without exposing credentials.
2. Verify the reference authentication mapping and Hysteria/QUIC compatibility.
3. Implement and test SOCKS5 TCP/UDP relay.
4. Implement and test the TUN-to-SOCKS bridge with protected Android sockets.
5. Report CONNECTED only after handshake, route installation, reachability and
   real bidirectional traffic have been verified.
