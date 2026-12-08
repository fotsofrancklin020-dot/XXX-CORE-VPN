package com.frankdev.xxxcorevpn.engine

import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Local account profile for HTTP Custom UDP Custom.
 *
 * This validates the endpoint and credentials only. The upstream project
 * publishes a Linux server binary, not an Android client implementation.
 */
data class XxxUdpCustomConfig(
    val serverHost: String,
    val serverPorts: String,
    val username: String,
    val password: String
) {
    fun validate(): XxxUdpCustomConfig {
        require(isValidServerHost(serverHost)) {
            "Le serveur doit être une adresse IP ou un hostname valide"
        }
        validatePorts(serverPorts)
        require(username.isNotBlank()) { "Identifiant UDP Custom manquant" }
        require(password.isNotBlank()) { "Mot de passe UDP Custom manquant" }
        return copy(
            serverHost = normalizeServerHost(serverHost),
            serverPorts = serverPorts.trim(),
            username = username.trim()
        )
    }

    companion object {
        private const val MAX_PORT_SPEC_LENGTH = 4096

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

        private fun validatePorts(value: String) {
            val spec = value.trim()
            require(spec.isNotEmpty()) { "Plage de ports requise" }
            require(spec.length <= MAX_PORT_SPEC_LENGTH) { "Plage de ports trop longue" }
            spec.split(',').forEach { item ->
                val part = item.trim()
                require(part.isNotEmpty()) { "Entrée de port vide" }
                val bounds = part.split('-')
                require(bounds.size in 1..2) { "Format de port invalide" }
                val first = bounds[0].toIntOrNull()
                    ?: throw IllegalArgumentException("Port invalide")
                val last = if (bounds.size == 2) {
                    bounds[1].toIntOrNull()
                        ?: throw IllegalArgumentException("Fin de plage invalide")
                } else first
                require(first in 1..65535 && last in 1..65535 && first <= last) {
                    "Port ou plage hors limites (1-65535)"
                }
            }
        }
    }
}
