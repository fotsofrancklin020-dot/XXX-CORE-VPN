package com.frankdev.xxxcorevpn.engine

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import hev.htproxy.TProxyService
import java.io.Closeable
import java.io.File

/**
 * Bridges Android's TUN packets to the loopback SOCKS5 inbound exposed by Xray.
 * The native library is built from the pinned upstream source in CI.
 */
class XxxHevTun2Socks(
    private val configDirectory: File,
    private val mtu: Int = 1500,
    private val ipv4: String = "10.77.0.1",
    private val ipv6: String = "fd77:77::1"
) : Closeable {
    data class Stats(
        val txPackets: Long,
        val txBytes: Long,
        val rxPackets: Long,
        val rxBytes: Long
    )

    private var started = false
    private var configFile: File? = null

    @Synchronized
    fun start(tun: ParcelFileDescriptor) {
        check(!started) { "Hev tun2socks est déjà démarré" }
        check(tun.fileDescriptor.valid()) { "Descripteur TUN invalide" }
        check(configDirectory.exists() || configDirectory.mkdirs()) {
            "Impossible de créer le répertoire de configuration"
        }

        val file = File(configDirectory, "xxx-core-tun2socks.yml")
        val yaml = buildString {
            appendLine("tunnel:")
            appendLine("  name: xxxcore")
            appendLine("  mtu: $mtu")
            appendLine("  multi-queue: false")
            appendLine("  ipv4: $ipv4")
            appendLine("  ipv6: '$ipv6'")
            appendLine("  icmp: 'off'")
            appendLine("socks5:")
            appendLine("  address: 127.0.0.1")
            appendLine("  port: 10808")
            appendLine("  udp: 'udp'")
            appendLine("misc:")
            appendLine("  log-level: warn")
        }
        file.writeText(yaml)

        check(TProxyService.TProxyStartService(file.absolutePath, tun.fd)) {
            "Impossible de créer le thread natif du pont TUN/SOCKS5"
        }
        configFile = file
        started = true

        // JNI returns as soon as pthread_create succeeds. The native worker can
        // still fail while parsing YAML or initializing the TUN/lwIP stack.
        // Require the worker to remain alive for a short stabilization window.
        try {
            repeat(10) {
                check(TProxyService.TProxyIsRunning()) {
                    "Le moteur natif Hev s'est arrêté pendant son initialisation (configuration ou TUN)"
                }
                SystemClock.sleep(100L)
            }
        } catch (error: Throwable) {
            runCatching { close() }
            throw error
        }
    }

    fun isRunning(): Boolean = started && TProxyService.TProxyIsRunning()

    fun stats(): Stats {
        val values = TProxyService.TProxyGetStats()
        require(values.size >= 4) { "Statistiques Hev invalides" }
        return Stats(values[0], values[1], values[2], values[3])
    }

    @Synchronized
    override fun close() {
        if (started) {
            check(TProxyService.TProxyStopService()) {
                "Échec de l'arrêt du pont TUN/SOCKS5"
            }
        }
        started = false
        configFile?.delete()
        configFile = null
    }
}
