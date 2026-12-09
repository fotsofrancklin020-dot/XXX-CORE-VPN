package com.frankdev.xxxcorevpn

import android.net.VpnService
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import mobile.Mobile
import mobile.SocketProtector

/**
 * Kotlin owner for the gomobile XXX-CORE UDP engine.
 *
 * Config contract:
 * {
 *   "type": "xxx-core-udp",
 *   "server": "vpn.example.net",
 *   "server_port": 443,
 *   "token": "server-issued-session-token",
 *   "server_name": "vpn.example.net", // optional; defaults to server
 *   "mtu": 1400,                       // optional
 *   "allow_insecure": false            // optional, explicit opt-in only
 * }
 *
 * The server must implement the XXX-CORE QUIC/TLS protocol v1. This is not
 * wire-compatible with arbitrary HTTP Custom / UDP Custom servers.
 */
class NativeUdpEngine(private val service: VpnService) {
    private var engine: mobile.Engine? = null

    @Synchronized
    fun start(config: JSONObject) {
        check(engine == null) { "XXX-CORE UDP engine already started" }

        require(config.optString("type").equals("xxx-core-udp", ignoreCase = true)) {
            "Configuration type must be xxx-core-udp"
        }

        val host = config.optString("server").trim()
        val port = config.optInt("server_port", 0)
        val token = config.optString("token").trim()
        val serverName = config.optString("server_name", host).trim().ifBlank { host }
        val mtu = config.optInt("mtu", 1400).coerceIn(576, 65535)
        val allowInsecure = config.optBoolean("allow_insecure", false)

        require(host.isNotBlank()) { "Serveur UDP manquant" }
        require(port in 1..65535) { "Port UDP invalide" }
        require(token.isNotBlank()) { "Jeton XXX-CORE manquant" }

        val tun = service.Builder()
            .setSession("XXX-CORE UDP")
            .setMtu(mtu)
            .addAddress("172.19.0.1", 30)
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")
            .establish() ?: error("Impossible de créer l'interface TUN Android")

        val tunFd = tun.detachFd()
        val candidate = Mobile.newEngine()
        try {
            candidate.start(
                tunFd.toLong(),
                mtu.toLong(),
                host,
                port.toLong(),
                serverName,
                token,
                allowInsecure,
                object : SocketProtector {
                    override fun protect(fd: Long): Boolean {
                        return service.protect(fd.toInt())
                    }
                }
            )
            engine = candidate
        } catch (error: Throwable) {
            try {
                ParcelFileDescriptor.adoptFd(tunFd).close()
            } catch (_: Throwable) {
            }
            try {
                candidate.stop()
            } catch (_: Throwable) {
            }
            throw error
        } finally {
            // detachFd transfers ownership to Go; closing this wrapper is safe.
            try { tun.close() } catch (_: Throwable) {}
        }
    }

    @Synchronized
    fun stop() {
        val active = engine ?: return
        engine = null
        active.stop()
    }

    fun isRunning(): Boolean = engine?.isRunning ?: false
    fun uploadBytes(): Long = engine?.uploadBytes ?: 0L
    fun downloadBytes(): Long = engine?.downloadBytes ?: 0L
    fun lastError(): String = engine?.lastError.orEmpty()
}
