package com.frankdev.xxxcorevpn.engine

import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress

/**
 * HTTP Custom UDP Custom profile.
 * The upstream client field is a single host:port-list value, e.g.
 * 173.214.164.104:1-65535. This model validates the profile only; it does
 * not pretend to implement the proprietary UDP Custom wire protocol.
 */
data class XxxUdpCustomConfig(
    val serverHostPort: String,
    val username: String,
    val password: String
) {
    data class Endpoint(val host: String, val ports: String)

    fun validate(): XxxUdpCustomConfig {
        val endpoint = parseServerHostPort(serverHostPort)
        require(username.isNotBlank()) { "Identifiant UDP Custom manquant" }
        require(password.isNotBlank()) { "Mot de passe UDP Custom manquant" }
        return copy(
            serverHostPort = formatServerHostPort(endpoint.host, endpoint.ports),
            username = username.trim()
        )
    }

    companion object {
        private const val MAX_PORT_SPEC_LENGTH = 4096

        fun parseServerHostPort(value: String): Endpoint {
            val input = value.trim()
            require(input.isNotEmpty() && input.length <= 4352 && !input.any { it.isWhitespace() }) {
                "Format serveur UDP Custom invalide"
            }
            val host: String
            val ports: String
            if (input.startsWith("[")) {
                val close = input.indexOf(']')
                require(close > 1 && close + 1 < input.length && input[close + 1] == ':') {
                    "IPv6 attendu sous la forme [adresse]:ports"
                }
                host = input.substring(1, close)
                ports = input.substring(close + 2)
                require(isValidIpv6(host)) { "Adresse IPv6 invalide" }
            } else {
                val separator = input.lastIndexOf(':')
                require(separator > 0 && separator < input.lastIndex) {
                    "Utilise serveur:port, liste ou plage (ex. 173.214.164.104:1-65535)"
                }
                host = input.substring(0, separator)
                ports = input.substring(separator + 1)
                require(!host.contains(':')) { "Une adresse IPv6 doit être entre crochets" }
            }
            require(isValidHost(host)) { "Adresse IP ou hostname invalide" }
            validatePortSpec(ports)
            return Endpoint(normalizeHost(host), ports.trim())
        }

        fun formatServerHostPort(host: String, ports: String): String =
            if (host.contains(':')) "[$host]:$ports" else "$host:$ports"

        private fun isValidHost(value: String): Boolean {
            val host = value.trim()
            if (host.isEmpty() || host.length > 253) return false
            if (host.contains(':')) return isValidIpv6(host)
            if (host.matches(Regex("[0-9.]+"))) {
                val parts = host.split(".")
                return parts.size == 4 && parts.all {
                    it.toIntOrNull()?.let { octet -> octet in 0..255 } == true
                }
            }
            return try {
                IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).split(".").all { label ->
                    label.isNotEmpty() && label.length <= 63 &&
                        label.first().isLetterOrDigit() && label.last().isLetterOrDigit()
                }
            } catch (_: IllegalArgumentException) { false }
        }

        private fun isValidIpv6(value: String): Boolean =
            try { InetAddress.getByName(value) is Inet6Address } catch (_: Exception) { false }

        private fun normalizeHost(value: String): String =
            if (value.contains(':')) value else IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES)

        private fun validatePortSpec(value: String) {
            val spec = value.trim()
            require(spec.isNotEmpty() && spec.length <= MAX_PORT_SPEC_LENGTH) {
                "Liste/plage de ports UDP requise ou trop longue"
            }
            spec.split(',').forEach { item ->
                val bounds = item.trim().split('-')
                require(item.isNotBlank() && bounds.size in 1..2) { "Format de ports invalide" }
                val first = bounds[0].toIntOrNull()
                    ?: throw IllegalArgumentException("Port invalide")
                val last = if (bounds.size == 2) bounds[1].toIntOrNull()
                    ?: throw IllegalArgumentException("Fin de plage invalide") else first
                require(first in 1..65535 && last in 1..65535 && first <= last) {
                    "Ports hors limites (1-65535)"
                }
            }
        }
    }
}
