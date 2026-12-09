# XXX-CORE UDP Custom — compatibility audit

Date: 2026-12-09
Target branch: `feature/xxx-core-android-bridge`

## Executive result

The Android ARM64 app builds, and the repository contains a working laboratory QUIC/TLS client implementation for the proprietary XXX-CORE protocol. This does **not** establish compatibility with HTTP Custom's UDP Custom service.

The UDP Custom form and the native engine currently have different configuration contracts. Do not label the current engine as HTTP Custom-compatible and do not report a production VPN connection until a compatible server and end-to-end forwarding test exist.

## Confirmed repository findings

### Android configuration path

- `MainActivity.showVpnAuthorizationGranted()` reads `imported_vmess_outbound` and refuses to start if it is blank.
- The service receives this outbound JSON through `EXTRA_OUTBOUND_JSON`.
- `FrankVpnService.startTunnel()` accepts only `type = xxx-core-udp`.
- `NativeUdpEngine.start()` requires `server`, one `server_port`, and a non-empty `token`; it optionally accepts `server_name`, `mtu`, and `allow_insecure`.
- The UI's UDP Custom form stores `udp_server`, `udp_ports`, `udp_username`, `udp_password`, `udp_sni`, `udp_auto_sni`, and `udp_allow_insecure`. These values are not currently converted into a compatible native-engine configuration.
- The server card still reads the imported VMess outbound, so it can display stale or unrelated server details when the user has selected UDP Custom.

### Go engine contract

- Android calls gomobile `Mobile.NewEngine().Start(... host, port, serverName, token, allowInsecure, protector)`.
- The Go client creates a protected UDP socket, performs TLS/QUIC setup, then authenticates on a QUIC stream by writing a newline-terminated token.
- The current client expects an `OK <session-id>` response.
- IP packets are sent as custom XXX-CORE QUIC DATAGRAM payloads with the `XCORE` header and a 1,200-byte maximum payload.
- The client uses ALPN `xcore-udp/1` through the transport TLS configuration.
- The current server's packet handler is optional. Without a packet handler, received datagrams are decoded and discarded rather than forwarded to the public Internet.
- The Android TUN MTU is configured as 1,400 while the custom datagram payload ceiling is 1,200. This needs an explicit MTU/packet-size design and tests.

### HTTP Custom reference analysis

Static analysis of the supplied HTTP Custom 8.0.22 Patch 2 ARM64 library identified a distinct Go module path `dev.epro/udp-custom/app`, Hysteria Core / QUIC dependencies, TLS and QUIC client configuration functions, and a local SOCKS5 bridge with TCP and UDP handlers.

These observations establish the broad architecture family only. They do **not** reveal enough to assert the exact ALPN, authentication framing, transport options, server-side forwarding behavior, or compatibility with a given `.hc` profile. The wider APK also contains unrelated networking components; symbols must be attributed to their module before conclusions are made.

## Blocking gaps

1. **Wire protocol:** XXX-CORE's `xcore-udp/1`, token line-authentication, XCORE datagram framing and session ID are proprietary. Shared use of QUIC does not make them Hysteria-compatible.
2. **Credentials:** the UI username/password pair cannot safely or correctly be converted into the current XXX-CORE token. The remote server's authentication contract must be established first.
3. **Port selection:** UI supports a port/range string, while the Go API accepts one integer port. Parsing and fallback behavior are not defined.
4. **Server forwarding:** a production server needs TUN or equivalent packet injection, IPv4/IPv6 forwarding, return traffic, routing, NAT/firewall policy, MTU handling and session isolation.
5. **Connection truthfulness:** QUIC handshake success and local byte counters do not prove Internet reachability. CONNECTED must require bidirectional packet flow plus a successful end-to-end connectivity probe.
6. **Lifecycle/security:** test cancellation during DNS, socket protection, handshake and tunnel start; validate certificate/SNI behavior; ensure credentials are not logged or included in notifications/telemetry.

## Required implementation sequence

### Phase A — Freeze and specify

- Preserve the current XXX-CORE protocol as a separate protocol until compatibility is proven.
- Document the reference protocol only from verified evidence or a legitimate server specification.
- Record exact client/server negotiation, ALPN, authentication, packet framing, congestion, keepalive, reconnect and error semantics.
- Do not copy third-party proprietary implementation code or bypass profile encryption.

### Phase B — Build a compatibility test harness

- Use a server implementation that is explicitly compatible with the intended protocol.
- Test TLS/SNI, authentication success/failure, TCP and UDP relay, packet sizes, IPv4/IPv6, loss, reconnect and cancellation.
- Add deterministic integration tests and packet captures with secrets redacted.
- Verify that a real destination receives requests and that replies return through the tunnel.

### Phase C — Android adapter

- Introduce a typed UDP Custom configuration model with host, parsed port candidates, username, password, SNI policy and certificate policy.
- Keep secrets in secure storage and pass them only through the runtime boundary.
- Add a separate engine adapter for the compatible transport; do not overload the current `token` field.
- Update server-card display and start/stop lifecycle to use the selected protocol profile.
- Preserve FREE, ADMIN and PAID authorization behavior.

### Phase D — Release gates

Do not publish a working/connected claim until all gates pass:

- Go unit and integration tests.
- ARM64 gomobile/AAR build.
- Android APK build and install on the target device.
- Server authentication and TLS/SNI tests.
- Bidirectional TCP and UDP traffic.
- IPv4 and IPv6 routing and DNS checks.
- No false CONNECTED state when forwarding is unavailable.
- No credential leakage in logs, notifications, crash reports or telemetry.

## Current decision

**No protocol conversion or production compatibility patch should be merged yet.** The next code change should follow a verified protocol specification and a compatible server test target. The current XXX-CORE engine remains a separate experimental transport and must be labeled accordingly.
