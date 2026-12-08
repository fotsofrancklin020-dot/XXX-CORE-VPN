package com.frankdev.xxxcorevpn.engine

import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.Closeable

/**
 * Owns the Android TUN descriptor. It does not claim that packets are being
 * forwarded: a packet pump/router must be attached before this interface is
 * used for a user-facing VPN connection.
 */
class XxxTunInterface private constructor(
    private val descriptor: ParcelFileDescriptor
) : Closeable {
    val fileDescriptor: Int
        get() = descriptor.fd

    override fun close() {
        descriptor.close()
    }

    companion object {
        fun establish(
            service: VpnService,
            config: XxxCoreEngineConfig,
            sessionName: String = "XXX-CORE Engine"
        ): XxxTunInterface {
            config.validate()

            val builder = service.Builder()
                .setSession(sessionName)
                .setMtu(config.mtu)
                .addAddress(config.ipv4Address, config.ipv4PrefixLength)

            config.ipv6Address?.let {
                builder.addAddress(it, config.ipv6PrefixLength)
            }

            if (config.ipv4DefaultRoute) {
                builder.addRoute("0.0.0.0", 0)
            }
            if (config.ipv6DefaultRoute && config.ipv6Address != null) {
                builder.addRoute("::", 0)
            }

            config.dnsServers.forEach(builder::addDnsServer)

            val descriptor = requireNotNull(builder.establish()) {
                "Android n'a pas établi l'interface TUN (autorisation VPN ou système)"
            }
            return XxxTunInterface(descriptor)
        }
    }
}
