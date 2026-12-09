# UDP Custom transport research (2026-12-09)

## Reference archive findings (verified from user's saved files)

The saved archive contains:
- `UDP CUSTOM 3 DAYS.hc` (3,672 bytes)
- `PARTIE 1.zip` and `PARTIE 2.zip`
- HTTP Custom 8.0.22 Patch 2 APK, ARM64 `libaio.so`, `libhev-socks5-tunnel.so`, `libtun2socks.so`, and an additional `udp XXX-CORE-VPN.hc` profile.

Both .hc profiles are binary/opaque when inspected as raw bytes; they are not plain JSON or readable text. Their actual credential payload must not be guessed or logged. A decoder/import-path investigation is still required.

The APK's Go build metadata was inspected directly with `go version -m`:
- Go toolchain: go1.26.8, GOOS=android, GOARCH=arm64, buildmode=c-shared.
- App module: `dev.epro/udp-custom/app` (local/private replacement, source not included).
- Hysteria module: `github.com/apernet/hysteria/core` (local/private replacement, no public version recorded).
- QUIC implementation: `github.com/apernet/quic-go v0.59.1-0.20260425001925-6c6cc9bcb716`.
- Xray core: `github.com/xtls/xray-core v1.260327.1-0.20260509173629-1bdb488c9ec0`.
- The APK also includes a distinct `libhev-socks5-tunnel.so` and `libtun2socks.so`.

Exported Go symbols include `ClientSession.StartConfig/Stop`, relay client session methods, SOCKS5 TCP/UDP handlers, and UDP Custom app symbols. This confirms a private gomobile app wrapper and SOCKS/TUN relay components. It does not expose the private app's full source, auth serialization, or exact wire framing.

## Verified protocol/architecture implications

- The reference app is built against the unversioned `github.com/apernet/hysteria/core` local replacement and its matching QUIC fork, not demonstrably against the public `core/v2 v2.14.0` API now in this project.
- Its QUIC fork version differs from this project's current dependency pin. Do not mix the reference binary's dependency assumptions with the current public Hysteria v2 API without an explicit compatibility build.
- The APK exposes SOCKS5 TCP/UDP relay functions and ships both hev SOCKS5 tunnel and tun2socks libraries. This strongly supports a Hysteria-to-SOCKS-to-TUN design, but exact wiring must be verified before copying it.
- A Hysteria core client uses a server-specific authentication contract. HTTP Custom username/password cannot be arbitrarily transformed into the Hysteria `Auth` string.
- The current XXX-CORE engine uses a separate `xcore-udp/1` raw-IP protocol. A shared use of QUIC does not make it compatible with HTTP Custom UDP Custom.
- The reference APK's private `dev.epro/udp-custom/app` and Hysteria module sources are not present in the archives; the APK symbol table and Go build info cannot prove the precise authentication mapping or handshake format.

## Consequences for XXX-CORE

1. Keep the UDP Custom profile model isolated from the existing `xxx-core-udp` token configuration.
2. Do not connect the current `xcore-udp/1` client to an arbitrary HTTP Custom server.
3. Before selecting a Hysteria dependency, reproduce the reference's core/QUIC API pair or prove that a newer public API interoperates with the target server.
4. Implement a protected UDP socket factory, SOCKS5 TCP/UDP relay and tested TUN-to-SOCKS bridge as separate, testable layers.
5. Establish the exact .hc import/decode path and auth serialization from the reference app or controlled protocol tests.
6. CONNECTED must wait for handshake, routes, reachability and real bidirectional traffic; a running process is not proof of connectivity.

## Public API references

- Hysteria core client (project's currently pinned API): https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/core/client/client.go
- Hysteria core config: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/core/client/config.go
- Hysteria UDP session: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/core/client/udp.go
- Hysteria UDP port hopping: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/extras/transport/udphop/conn.go
- Hysteria SOCKS5 relay: https://github.com/HyNetworks/hysteria/blob/38026c0c0f023d218becccc37dae1028803e1438/app/internal/socks5/server.go


## Additional public server-side research (2026-12-09)

The public repository `http-custom/udp-custom` is an installer/manager, not the UDP Custom server source. Its tracked server payload is a prebuilt Linux x86_64 executable named `udp-custom-linux-amd64`; the implementation source is not present in the repository. The installer configures the daemon with `auth.mode = "passwords"`, stream/receive buffers, and a separate `udpgw` service listening locally on `127.0.0.1:7800`. The UDP Custom service runs the opaque server binary. Its management scripts create/manage Linux user accounts, but this alone does not establish the client authentication wire format.

The repository README also describes excluding already-used UDP ports and the server configuration exposes no Hysteria ALPN, TLS, QUIC or Hysteria authentication settings. Therefore, the public server-side evidence does **not** validate the current Hysteria v2 client adapter as compatible. The correct conclusion remains that the actual server protocol is opaque until its binary or a protocol specification is legitimately analyzed.

A public Hysteria issue discussing HTTP Custom's proprietary UDP behavior describes a different pattern involving UDP requests across a port sequence. That is community commentary, not a normative protocol specification; it is another reason not to equate ordinary Hysteria time-based port hopping with HTTP Custom's implementation.

References:
- https://github.com/http-custom/udp-custom (public installer/manager and binary payload)
- https://github.com/HyNetworks/hysteria/issues/999 (community discussion referencing HTTP Custom proprietary UDP behavior)
- https://github.com/http-custom/udp-custom/blob/main/config/config.json
- https://github.com/http-custom/udp-custom/blob/main/config/udpgw.service


### Clarification from Hysteria issue #999

Issue #999 is not a protocol specification. Its author describes a proprietary behavior as sending a UDP request for each new connection to sequential ports (example range 6000–60000), and explicitly frames the use case as bypassing captive portals / expired data packages. This is materially different from Hysteria's timer-based UDP port hopping. The issue contains no packet format, authentication algorithm, encryption details, server implementation, or interoperable test vectors.

XXX-CORE will not implement captive-portal or expired-plan circumvention. Any production UDP Custom implementation must be tested against an authorized server and documented authentication/wire-protocol specification. Legitimate port selection/hopping can be implemented only as ordinary transport behavior, not as a mechanism to evade network access controls.
