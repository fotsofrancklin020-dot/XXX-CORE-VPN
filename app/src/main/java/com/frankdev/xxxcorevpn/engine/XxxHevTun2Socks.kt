package com.frankdev.xxxcorevpn.engine

import android.util.Log
import hev.htproxy.TProxyService
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * JNI adapter for HevSocks5Tunnel 2.20.0.
 * A local SOCKS5-to-VMess bridge must be listening before start() is called.
 * This adapter is intentionally not attached to FrankVpnService yet.
 */
class XxxHevTun2Socks(
    private val configDirectory: File,
    private val engineConfig: XxxCoreEngineConfig,
    private val socks5: Socks5Endpoint = Socks5Endpoint()
) : Closeable {
    data class Socks5Endpoint(
        val address: String = "127.0.0.1",
        val port: Int = 10808,
        val udpMode: UdpMode = UdpMode.UDP,
        val username: String? = null,
        val password: String? = null
    ) {
        init {
            require(address == "127.0.0.1" || address == "::1") {
                "Le relais SOCKS5 doit rester local pour éviter les boucles VPN"
            }
            require(port in 1..65535) { "Port SOCKS5 invalide" }
            require((username == null) == (password == null)) {
                "Identifiant et mot de passe SOCKS5 doivent être fournis ensemble"
            }
        }
    }

    enum class UdpMode(val yamlValue: String) {
        UDP("udp"), TCP("tcp")
    }

    data class TrafficStats(
        val transmittedPackets: Long,
        val transmittedBytes: Long,
        val receivedPackets: Long,
        val receivedBytes: Long
    )

    private var started = false
    private var configFile: File? = null

    @Synchronized
    @Throws(IOException::class)
    fun start(tun: XxxTunInterface): Boolean {
        check(!started) { "Hev tun2socks est déjà démarré" }
        engineConfig.validate()
        check(tun.fileDescriptor >= 0) { "Descripteur TUN invalide" }

        synchronized(PROCESS_LOCK) {
            check(!TProxyService.TProxyIsRunning()) {
                "Une autre instance Hev tun2socks est déjà active"
            }
            val file = writeConfig()
            val accepted = TProxyService.TProxyStartService(file.absolutePath, tun.fileDescriptor)
            if (!accepted) {
                file.delete()
                throw IOException("Hev tun2socks a refusé le démarrage")
            }
            configFile = file
            started = true
            Log.i(TAG, "Hev tun2socks 2.20.0 démarré; SOCKS5 local=\${socks5.address}:\${socks5.port}")
            return true
        }
    }

    fun isRunning(): Boolean = TProxyService.TProxyIsRunning()

    fun trafficStats(): TrafficStats {
        val values = TProxyService.TProxyGetStats()
        check(values != null && values.size >= 4) {
            "Statistiques Hev tun2socks indisponibles"
        }
        return TrafficStats(values[0], values[1], values[2], values[3])
    }

    @Synchronized
    override fun close() {
        if (!started) return
        synchronized(PROCESS_LOCK) {
            if (TProxyService.TProxyIsRunning()) {
                check(TProxyService.TProxyStopService()) {
                    "Échec de l'arrêt de Hev tun2socks"
                }
            }
            started = false
            configFile?.delete()
            configFile = null
            Log.i(TAG, "Hev tun2socks arrêté")
        }
    }

    @Throws(IOException::class)
    private fun writeConfig(): File {
        if (!configDirectory.exists() && !configDirectory.mkdirs()) {
            throw IOException("Impossible de créer le dossier de configuration XXX-CORE")
        }
        val file = File.createTempFile("hev-socks5-", ".yml", configDirectory)
        val lines = mutableListOf(
            "tunnel:",
            "  name: tun0",
            "  mtu: \${engineConfig.mtu}",
            "  ipv4: \${yaml(engineConfig.ipv4Address)}"
        )
        engineConfig.ipv6Address?.let { lines += "  ipv6: \${yaml(it)}" }
        lines += listOf(
            "",
            "socks5:",
            "  address: \${yaml(socks5.address)}",
            "  port: \${socks5.port}",
            "  udp: \${yaml(socks5.udpMode.yamlValue)}"
        )
        socks5.username?.let { lines += "  username: \${yaml(it)}" }
        socks5.password?.let { lines += "  password: \${yaml(it)}" }
        try {
            file.writeText(lines.joinToString(separator = "\\n", postfix = "\\n"), Charsets.UTF_8)
        } catch (error: Exception) {
            file.delete()
            throw IOException("Impossible d'écrire la configuration Hev", error)
        }
        return file
    }

    private fun yaml(value: String): String =
        "\\"" + value.replace("\\\\", "\\\\\\\\").replace("\\"", "\\\\\\\"")
            .replace("\\n", "\\\\n").replace("\\r", "\\\\r") + "\\""

    companion object {
        private const val TAG = "XXX-CORE-HEV"
        private val PROCESS_LOCK = Any()
    }
}
