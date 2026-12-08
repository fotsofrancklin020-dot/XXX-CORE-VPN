package com.frankdev.xxxcorevpn.engine

import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Account profile for the HTTP Custom UDP Custom server.
 *
 * listenerPort is the server's client-facing UDP listener (36712 by default).
 * portRange is the account's forwarded destination UDP port range (1-65535).
 * They are separate concepts and must never be interchanged.
 *
 * This model does not implement the proprietary UDP Custom handshake.
 */
data class XxxUdpCustomConfig(
    val serverHost: String,
    val listenerPort: Int = DEFAULT_LISTENER_PORT,
    val portRange: String = DEFAULT_PORT_RANGE,
    val username: String,
    val password: String
) {
    fun validate(): XxxUdpCustomConfig {
        require(isValidServerHost(serverHost)) {
            "Le serveur doit être une adresse IP ou un hostname valide"
        }
        require(listenerPort in 1..65535) { "Port d'écoute serveur invalide" }
        validatePortRange(portRange)
        require(username.isNotBlank()) { "Identifiant UDP Custom manquant" }
        require(password.isNotBlank()) { "Mot de passe UDP Custom manquant" }
        return copy(
            serverHost = normalizeServerHost(serverHost),
            portRange = portRange.trim(),
            username = username.trim()
        )
    }

    companion object {
        const val DEFAULT_LISTENER_PORT = 36712
        const val DEFAULT_PORT_RANGE = "1-65535"
        private const val MAX_PORT_RANGE_LENGTH = 4096

        fun isValidServerHost(value: String): Boolean {
            val host = value.trim()
            if (host.isEmpty() || host.length > 253 || host.any { it.isWhitespace() }) return false
            val unwrapped = if (host.startsWith("[") && host.endsWith("]")) {
                host.substring(1, host.length - 1)
            } else host
            if (unwrapped.contains(':')) {
                return try {
                    InetAddress.getByName(unwrapped) is Inet6Address
                } catch (_: Exception) {
                    false
                }
            }
            if (unwrapped.matches(Regex("[0-9.]+"))) {
                val parts = unwrapped.split(".")
                return parts.size == 4 && parts.all {
                    it.toIntOrNull()?.let { octet -> octet in 0..255 } == true
                }
            }
            return isValidHostname(unwrapped)
        }

        private fun isValidHostname(value: String): Boolean {
            if (value.isBlank() || value.length > 253 || value.startsWith(".") || value.endsWith(".")) {
                return false
            }
            return try {
                IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).split(".").all { label ->
                    label.isNotEmpty() && label.length <= 63 &&
                        label.first().isLetterOrDigit() && label.last().isLetterOrDigit()
                }
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        private fun normalizeServerHost(value: String): String {
            val host = value.trim()
            val unwrapped = if (host.startsWith("[") && host.endsWith("]")) {
                host.substring(1, host.length - 1)
            } else host
            return if (unwrapped.contains(':')) unwrapped
            else IDN.toASCII(unwrapped, IDN.USE_STD3_ASCII_RULES)
        }

        private fun validatePortRange(value: String) {
            val spec = value.trim()
            require(spec.isNotEmpty()) { "Plage de ports UDP requise" }
            require(spec.length <= MAX_PORT_RANGE_LENGTH) { "Plage de ports trop longue" }
            spec.split(',').forEach { item ->
                val part = item.trim()
                require(part.isNotEmpty()) { "Entrée de port vide" }
                val bounds = part.split('-')
                require(bounds.size in 1..2) { "Format de plage invalide" }
                val first = bounds[0].toIntOrNull()
                    ?: throw IllegalArgumentException("Port de début invalide")
                val last = if (bounds.size == 2) {
                    bounds[1].toIntOrNull()
                        ?: throw IllegalArgumentException("Port de fin invalide")
                } else first
                require(first in 1..65535 && last in 1..65535 && first <= last) {
                    "Plage de ports hors limites (1-65535)"
                }
            }
        }
    }
}
