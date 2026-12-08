package com.frankdev.xxxcorevpn.engine

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Configuration minimale du plan TUN XXX-CORE.
 *
 * This class deliberately does not accept a proxy/outbound definition yet:
 * protocol and transport support will be implemented and tested separately.
 */
data class XxxCoreEngineConfig(
    val mtu: Int = DEFAULT_MTU,
    val ipv4Address: String = DEFAULT_IPV4_ADDRESS,
    val ipv4PrefixLength: Int = 30,
    val ipv6Address: String? = DEFAULT_IPV6_ADDRESS,
    val ipv6PrefixLength: Int = 126,
    val ipv4DefaultRoute: Boolean = true,
    val ipv6DefaultRoute: Boolean = true,
    val dnsServers: List<String> = DEFAULT_DNS_SERVERS
) {
    fun validate() {
        require(mtu in MIN_MTU..MAX_MTU) { "MTU hors limites: $mtu" }
        require(ipv4PrefixLength in 1..32) { "Préfixe IPv4 invalide" }
        require(ipv6PrefixLength in 1..128) { "Préfixe IPv6 invalide" }

        val ipv4 = parseLiteral(ipv4Address)
        require(ipv4 is Inet4Address) { "L'adresse TUN IPv4 doit être une IPv4 littérale" }

        ipv6Address?.let {
            val ipv6 = parseLiteral(it)
            require(ipv6 is Inet6Address) { "L'adresse TUN IPv6 doit être une IPv6 littérale" }
        }

        require(ipv4DefaultRoute || ipv6DefaultRoute) {
            "Au moins une route par défaut doit être activée"
        }
        require(dnsServers.isNotEmpty()) { "Au moins un serveur DNS est requis" }
        dnsServers.forEach { dns ->
            require(parseLiteral(dns) != null) { "Adresse DNS invalide: $dns" }
        }
    }

    private fun parseLiteral(value: String): InetAddress {
        require(value.isNotBlank() && '%' !in value && value.none { it.isWhitespace() }) {
            "Adresse IP littérale invalide: $value"
        }
        require(value.matches(Regex("[0-9a-fA-F:.]+"))) {
            "Les noms d'hôte ne sont pas acceptés ici: $value"
        }
        return InetAddress.getByName(value)
    }

    companion object {
        const val MIN_MTU = 1280
        const val MAX_MTU = 9000
        const val DEFAULT_MTU = 1500
        const val DEFAULT_IPV4_ADDRESS = "10.77.0.1"
        const val DEFAULT_IPV6_ADDRESS = "fd77:77::1"
        val DEFAULT_DNS_SERVERS = listOf("1.1.1.1", "8.8.8.8")
    }
}
