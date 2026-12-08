package com.frankdev.xxxcorevpn.engine

import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Validated local profile model for an HTTP Custom UDP Custom account.
 *
 * The public ePro Dev repository distributes a server-side binary and scripts,
 * not an Android client SDK or a documented client handshake. This model only
 * validates and stores profile fields; it does not implement the wire protocol.
 */
data class XxxUdpCustomConfig(
    val serverHost: String,
    val serverPorts: String,
    val username: String,
    val password: String,
    val sni: String? = null,
    val autoSni: Boolean = sni.isNullOrBlank(),
    val allowInsecure: Boolean = false,
    val rxSpeedMbps: Int = 50,
    val txSpeedMbps: Int = 10,
    val receiveWindow: Int = 2,
    val udpIdleTimeoutSeconds: Int = 30,
    val disablePathMtuDiscovery: Boolean = false
) {
    fun validate(): XxxUdpCustomConfig {
        require(isValidServerHost(serverHost)) {
            "Le serveur doit être une adresse IP ou un hostname valide"
        }
        validatePorts(serverPorts)
        require(username.isNotBlank()) { "Identifiant UDP Custom manquant" }
        require(password.isNotBlank()) { "Mot de passe UDP Custom manquant" }
        require(sni.isNullOrBlank() || isValidHostname(sni)) {
            "SNI invalide"
        }
        require(rxSpeedMbps in 1..100_000) { "Vitesse RX invalide (1-100000)" }
        require(txSpeedMbps in 1..100_000) { "Vitesse TX invalide (1-100000)" }
        require(receiveWindow in 1..256) { "Fenêtre de réception invalide (1-256)" }
        require(udpIdleTimeoutSeconds in 5..600) { "Délai UDP invalide (5-600 secondes)" }
        return copy(
            serverHost = normalizeServerHost(serverHost),
            serverPorts = serverPorts.trim(),
            username = username.trim(),
            sni = sni?.trim()?.takeIf { it.isNotEmpty() },
            autoSni = sni.isNullOrBlank()
        )
    }

    companion object {
        private const val MAX_PORT_SPEC_LENGTH = 4096

        fun isValidServerHost(value: String): Boolean {
            val host = value.trim()
            if (host.isEmpty() || host.any { it.isWhitespace() }) return false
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
                val ascii = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES)
                ascii.split(".").all { label ->
                    label.isNotEmpty() && label.length <= 63 &&
                        label.first().isLetterOrDigit() &&
                        label.last().isLetterOrDigit()
                }
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        private fun normalizeServerHost(value: String): String {
            val host = value.trim()
            return if (host.startsWith("[") && host.endsWith("]")) {
                host.substring(1, host.length - 1)
            } else if (host.contains(':')) {
                host
            } else {
                IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES)
            }
        }

        private fun validatePorts(value: String) {
            val spec = value.trim()
            require(spec.isNotEmpty()) { "Plage de ports requise" }
            require(spec.length <= MAX_PORT_SPEC_LENGTH) { "Plage de ports trop longue" }
            spec.split(',').forEach { item ->
                val part = item.trim()
                require(part.isNotEmpty()) { "Entrée de port vide" }
                val bounds = part.split('-')
                require(bounds.size in 1..2) { "Format de port invalide" }
                val start = bounds[0].toIntOrNull()
                    ?: throw IllegalArgumentException("Port invalide")
                val end = if (bounds.size == 2) {
                    bounds[1].toIntOrNull()
                        ?: throw IllegalArgumentException("Fin de plage invalide")
                } else start
                require(start in 1..65535 && end in 1..65535 && start <= end) {
                    "Port ou plage hors limites (1-65535)"
                }
            }
        }
    }
}
