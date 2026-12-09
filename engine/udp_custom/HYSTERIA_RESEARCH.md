# UDP Custom transport research (2026-12-09)

## Verified findings

- The HTTP Custom APK inspected for this project contains Hysteria-related Go modules and UDP Custom symbols. Its UDP Custom package exposes a client session, QUIC setup, a local SOCKS5 server, and TCP/UDP relay handlers.
- The APK's symbol table is not source code. It does not establish the exact Hysteria version, ALPN, authentication encoding, or server-side compatibility.
- The upstream Hysteria core API exposes `client.NewClient(*client.Config)`, `Client.TCP(addr)`, and `Client.UDP()`. UDP is a SOCKS-style destination-address datagram API, not a raw IP-packet tunnel API.
- The upstream Hysteria client authenticates through an HTTP/3 request. Its core config has one `Auth string`; it does not define separate username and password fields.
- The upstream Hysteria app architecture is: Hysteria core client -> local SOCKS5 TCP/UDP relay -> TUN-to-SOCKS adapter. This is materially different from the current XXX-CORE packet protocol.
- Hysteria's optional UDP port-hopping transport accepts port lists/ranges and uses a custom `net.PacketConn`. Its socket factory can therefore be adapted to Android's `VpnService.protect(fd)` callback.
- Hysteria core v2 uses module path `github.com/apernet/hysteria/core/v2`, Go 1.26+, and its own QUIC fork `github.com/apernet/quic-go`. The current XXX-CORE engine uses `github.com/quic-go/quic-go`; both dependencies must be evaluated and pinned deliberately.

## Consequences for XXX-CORE

1. Do not feed the UDP Custom username/password directly into the existing XXX-CORE token field. They are different authentication contracts.
2. Do not connect the current `xcore-udp/1` client to an arbitrary HTTP Custom server. A shared use of QUIC is not protocol compatibility.
3. A Hysteria-core adapter alone is insufficient for VPN traffic. It must be paired with a tested local SOCKS5 TCP/UDP relay and a TUN-to-SOCKS implementation.
4. The HTTP Custom APK's exact credential mapping and exact Hysteria protocol version must be established before claiming compatibility with the user's `.hc` profile or server.
5. The production server must implement the matching Hysteria protocol and UDP forwarding. A standard Cloudflare Worker cannot provide the Linux TUN/NAT forwarding required by the existing raw-IP XXX-CORE engine.

## Next implementation gates

- Pin and compile a specific Hysteria core version in an isolated Go package; keep the existing engine untouched.
- Implement and test a protected UDP socket factory, including port-range hopping if required.
- Determine the reference client's authentication serialization from authoritative source or controlled protocol tests.
- Integrate a local SOCKS5 TCP/UDP relay and a supported Android TUN-to-SOCKS bridge.
- Only then wire the Android UDP Custom form to this transport and verify real bidirectional traffic against a compatible server.

## Upstream API references

- Hysteria core client: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/core/client/client.go
- Hysteria core config: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/core/client/config.go
- Hysteria UDP session: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/core/client/udp.go
- Hysteria UDP port hopping: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/extras/transport/udphop/conn.go
- Hysteria SOCKS5 relay: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/app/internal/socks5/server.go
