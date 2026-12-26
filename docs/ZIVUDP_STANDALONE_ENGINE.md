# ZIVUDP standalone engine — implementation notes

## Status

This branch is an isolated experiment based on PR #22 head. It does not change the existing ThroneCore path and is not enabled in the production connection flow.

Implemented in this first slice:
- A Kotlin configuration parser for the manual ZIVUDP profile.
- Validation for host, UDP ports and ranges, duplicate/overlapping ranges, credentials, TLS SNI/insecure flag, and hopping interval.
- Compatibility with this app's existing `server_ports` JSON array format (for example `["6000:19999"]`) and single `server_port`.
- Conversion of the app's colon range notation to Hysteria v1 endpoint notation.

Not implemented yet:
- No Hysteria process or library is launched.
- No TUN descriptor is passed to a native process.
- No UDP socket is protected/bound to Android's underlying network.
- No real server handshake, authentication, packet forwarding, port hopping, or live traffic stats have been tested.
- This parser is not proof that every provider's ZIVUDP server uses Hysteria v1 semantics.

## Findings carried forward from the supplied ARM64 archive

Static ELF inspection found an ARM64 Go executable named `libuz.so` whose Go build metadata identifies an Apernet Hysteria v1 application at revision `405572dc6e335c29ab28011bcfa9e0db2c45a4b4`, with QUIC implementation metadata for quic-go v0.40.1. This is strong evidence that the analysed application bundles Hysteria v1. It does not establish that the ZIVUDP selector always invokes this executable or that every ZIVUDP provider is wire-compatible.

The archive also contained a BadVPN tun2socks executable and a JNI packet parser library. Their presence alone does not establish the proprietary packet format or the exact runtime call path.

## Required standalone architecture

1. **Access controller (existing Kotlin app):** keep FREE, ADMIN, MANUAL and PAID authorization decisions in XXX-CORE VPN. The transport must not create or mutate account sessions.
2. **Hysteria v1 transport:** use a pinned, reproducible source revision; do not reimplement QUIC/TLS. Confirm the provider's obfuscation/auth format against a controlled test endpoint before claiming compatibility.
3. **Android socket protection:** every transport UDP socket, including sockets recreated during port hopping, must bypass the VPN TUN. Preferred design is an Android-owned protected socket supplied to the Go transport through a narrow JNI/FD bridge or a custom packet-connection factory. A CLI process that opens its own UDP sockets is not acceptable until this is solved.
4. **TUN bridge:** the VPN service owns the TUN descriptor. Any native bridge must have explicit descriptor ownership, deterministic shutdown, and no double-close. Do not start a second VpnService/TUN.
5. **Observability:** emit state transitions without secrets: config validated, TUN established, protected socket ready, QUIC handshake, auth result, first packet, hop, counters and stop reason. Local byte counters must not be described as provider/X-UI server counters.

## Critical Android networking constraint

A full-device VPN routes the app's ordinary traffic into its TUN. If the Hysteria UDP socket is not protected with `VpnService.protect()` (or equivalently bound to the underlying network), its packets can be routed back into its own TUN, causing a routing loop. Port hopping makes this harder because each newly opened UDP socket must also be protected before it sends packets.

Therefore, the standalone engine must not be wired into `FrankVpnService` until the socket ownership/protection API is proven with an integration test. Excluding only the current server IP is a fallback, not a robust solution: DNS changes, multi-address hosts and port-hop socket recreation can invalidate it.

## Validation plan

### Parser tests
- Single port and IPv4/IPv6 host formatting.
- Single range in the app's `server_ports` array format.
- Multiple comma-separated ranges.
- Reject zero, >65535, reversed, malformed, duplicate and overlapping ranges.
- Reject missing host, missing UDP port and missing auth.
- Accept/default a 30-second hop interval for hopping; reject malformed/out-of-range durations.
- Confirm errors and logs never include credentials or obfuscation secrets.

### Native transport tests (not yet run)
- Build the pinned Go transport for Android arm64.
- Prove every initial and hopped UDP socket is protected/bound outside the VPN.
- Verify QUIC handshake, SNI, authentication and obfuscation with a controlled ZIVUDP endpoint.
- Verify TCP, UDP and DNS traffic through TUN; reconnect and stop cleanly.
- Confirm port hopping works end-to-end (server-side forwarding/NAT must also be configured).
- Compare local app counters separately from any provider-side statistics.

## Release gate

No production enablement, no APK advertised as functional ZIVUDP, and no merge until the native transport, Android socket protection, TUN forwarding and a real provider handshake all pass. Existing ThroneCore protocols and FREE/ADMIN/PAID access paths must remain unchanged.
