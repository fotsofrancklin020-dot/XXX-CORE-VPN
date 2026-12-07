# HevSocks5Tunnel integration

XXX-CORE pins the upstream **HevSocks5Tunnel 2.20.0** Android AAR from:
https://github.com/heiher/hev-socks5-tunnel/releases/tag/2.20.0

- Upstream license: MIT (see `HEV-SOCKS5-TUNNEL-LICENSE.txt`).
- Upstream AAR SHA-256: `ae8a2e96b80b4eccccd037805a4bb4a278090c89dbcae8bc6fcb7634e9a255b9`.
- Android JNI class: `hev.htproxy.TProxyService`.
- The build downloads the pinned AAR and verifies its digest before Gradle runs.

## Responsibility boundary

HevSocks5Tunnel is a **TUN-to-SOCKS5 adapter**, not a VMess implementation.
It handles IP packet TCP/UDP sessions and relays them to a SOCKS5 endpoint.
XXX-CORE remains responsible for the local SOCKS5-to-VMess bridge, VMess
authentication/transport/TLS, DNS policy, session diagnostics, and deciding
when a VPN connection is truly usable.

`XxxHevTun2Socks` is an isolated adapter and is not yet attached to
`FrankVpnService`. Do not start it until the local SOCKS5-to-VMess bridge is
implemented, listening, and protected against routing loops. A successful JNI
start only means the native worker thread was created; it does not prove a
SOCKS5 handshake, VMess connection, or returned user traffic.

Keep the owning `ParcelFileDescriptor` alive until Hev has stopped. Stop Hev
before closing the TUN descriptor. Native traffic counters are packet/byte
counters, not proof of end-to-end application success.

## Local build

The Android build workflow downloads the pinned AAR into `app/libs/`.
For a local Gradle build, place the same verified release asset at
`app/libs/hev-socks5-tunnel.aar` first.


CI note: the native adapter must pass the Android ARM64 compilation before any runtime wiring is attempted. Compilation is not an end-to-end VPN connectivity test.
