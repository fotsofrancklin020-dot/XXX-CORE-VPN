# XXX-CORE UDP Custom — compatibility audit

Date: 2026-12-09  
Target branch: `feature/xxx-core-android-bridge`

## Executive result

The Android ARM64 app build and the isolated UDP engine tests have passed on the preceding validated revision. The repository now contains UDP Custom profile parsing/validation, a protected UDP socket factory, a Hysteria v2 client constructor and a UDP port-hopping factory.

**HTTP Custom UDP Custom is not yet operational end-to-end.** Android still launches the separate `xxx-core-udp` engine. The Hysteria adapter is not wired into gomobile, the Android service or the TUN packet path. The exact HTTP Custom authentication and wire protocol remain unverified.

## Confirmed implementation

- `engine/udp_custom` validates server host, port lists/ranges, credentials, SNI and TLS policy.
- Profile JSON parsing is deliberately separate from the `xxx-core-udp` token configuration.
- `ProtectedPacketConnFactory` requests Android socket protection before UDP traffic.
- `PortHoppingPacketConnFactory` uses Hysteria's UDP-hop transport.
- `NewHysteriaClient` refuses to start without a non-empty authentication value supplied by the caller. It does not derive that value from username/password.
- Unit tests cover configuration parsing/validation and transport-factory behavior.

## Confirmed Android limitation

- `FrankVpnService.startTunnel()` accepts `type = xxx-core-udp`.
- `NativeUdpEngine.kt` calls gomobile `mobile.Engine`, whose Go implementation uses the custom `xcore-udp/1` protocol and server-issued token.
- The Android UDP Custom form values are not currently passed into `engine/udp_custom`.
- No SOCKS5 TCP/UDP relay or UDP Custom TUN bridge is connected to Android.
- The current service's successful native start is not evidence of HTTP Custom server compatibility or public Internet reachability.

## Reference evidence and limits

The supplied HTTP Custom APK contains a private `dev.epro/udp-custom/app` module, a private/local Hysteria core replacement, a QUIC fork, SOCKS5 TCP/UDP symbols and TUN bridge libraries. This supports a broad Hysteria-to-SOCKS-to-TUN architecture hypothesis only.

The APK does not provide the private source code or enough evidence to establish:
- exact ALPN and QUIC version compatibility;
- username/password serialization and authentication framing;
- server-side packet framing and forwarding semantics;
- exact mapping of profile tuning flags.

The opaque `.hc` profiles are not plain JSON. The app's proprietary decoder is not reproduced here. Do not guess its encryption/decryption or authentication behavior.

## Blocking gaps

1. **Authentication and wire compatibility:** no verified mapping from HTTP Custom credentials to Hysteria `Auth`; public Hysteria v2.14.0 compatibility with the reference server is not established.
2. **SOCKS relay:** no TCP/UDP SOCKS5 relay implementation is connected to this adapter.
3. **TUN bridge:** no packet translation/forwarding path connects Android TUN traffic to the Hysteria adapter.
4. **Android lifecycle:** no separate gomobile UDP Custom API is exposed or called by the service.
5. **Server routing:** server-side TUN/NAT/forwarding behavior and return traffic have not been tested.
6. **Connection truthfulness:** a transport handshake or local engine-running flag is not proof of Internet access; require bidirectional traffic and an end-to-end reachability probe.

## Safe implementation sequence

1. Obtain a legitimate protocol specification or controlled compatible server/test account. Establish ALPN, QUIC compatibility, authentication, packet framing and relay semantics.
2. Implement and test the verified authentication adapter.
3. Implement SOCKS5 TCP/UDP relay with unit and integration tests.
4. Implement a TUN-to-relay bridge with IPv4/IPv6, MTU, DNS, cancellation and Android socket-protection tests.
5. Expose a separate gomobile API and wire it into Android's selected UDP Custom profile path.
6. Verify ARM64 build, install on the target device, real TCP/UDP traffic, DNS, IPv4/IPv6 and failure handling.

## Release decision

Do not label the current APK as HTTP Custom UDP Custom-compatible and do not claim a working connection. Keep the existing `xxx-core-udp` protocol separate. The remaining gaps require verified protocol behavior and a compatible server target; guessing credential conversion or packet framing would create a false implementation.
