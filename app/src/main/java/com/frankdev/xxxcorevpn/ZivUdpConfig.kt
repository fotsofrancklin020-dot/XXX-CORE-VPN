package com.frankdev.xxxcorevpn

import org.json.JSONObject

/**
 * Validated, secret-bearing input for the standalone ZIVUDP transport.
 *
 * This class deliberately does not start a tunnel. It validates the Hysteria-v1
 * connection parameters before they are handed to a native transport backend.
 * Never include [auth] or [obfsPassword] in logs or exception messages.
 */
data class ZivUdpConfig(
    val host: String,
    val portSpec: String,
    val portRanges: List<PortRange>,
    val auth: String,
    val obfsPassword: String?,
    val serverName: String,
    val allowInsecure: Boolean,
    val hopIntervalSeconds: Int?
) {
    data class PortRange(val first: Int, val last: Int) {
        init {
            require(first in 1..65535 && last in first..65535) {
                "Invalid UDP port range"
            }
        }

        val count: Int get() = last - first + 1
    }

    val usesPortHopping: Boolean get() = portRanges.sumOf { it.count } > 1

    /** Hysteria v1 endpoint notation: host:port[,port-range]. */
    fun hysteriaServerAddress(): String {
        val endpointHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        return "$endpointHost:$portSpec"
    }

    companion object {
        private val PORT_TOKEN = Regex("^(\\d+)(?:-(\\d+))?$")
        private val DURATION = Regex("^(\\d+)(ms|s|m)$")

        fun fromJson(json: String): ZivUdpConfig {
            val root = JSONObject(json)
            val host = root.optString("server").trim()
            require(host.isNotEmpty()) { "ZIVUDP: serveur/host manquant" }
            require(host.none { it.isWhitespace() || it == '/' || it == '@' }) {
                "ZIVUDP: format du host invalide"
            }

            // XXX-CORE VPN stores port hopping as a JSON array, e.g. ["6000:19999"].
            // Sing-box uses ':' for ranges; Hysteria v1 endpoint notation uses '-'.
            val rawPorts = when {
                root.optJSONArray("server_ports") != null -> {
                    val array = root.getJSONArray("server_ports")
                    (0 until array.length()).joinToString(",") {
                        array.optString(it).trim().replace(':', '-')
                    }
                }
                root.has("server_ports") -> root.optString("server_ports").trim().replace(':', '-')
                root.has("server_port") -> root.opt("server_port").toString().trim()
                else -> ""
            }
            require(rawPorts.isNotEmpty()) { "ZIVUDP: port UDP manquant" }
            val ranges = parsePortRanges(rawPorts)

            val auth = sequenceOf("auth_str", "auth", "password")
                .map { root.optString(it).trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
            require(auth.isNotEmpty()) { "ZIVUDP: identifiant/password manquant" }

            val obfs = root.optString("obfs").trim().ifEmpty { null }
            val tls = root.optJSONObject("tls")
            val serverName = sequenceOf(
                root.optString("server_name").trim(),
                root.optString("sni").trim(),
                tls?.optString("server_name")?.trim().orEmpty()
            ).firstOrNull { it.isNotEmpty() } ?: host.removeSurrounding("[", "]")

            val insecure = root.optBoolean(
                "insecure",
                tls?.optBoolean("insecure", false) ?: false
            )

            val interval = if (ranges.sumOf { it.count } > 1) {
                parseHopInterval(root.optString("hop_interval").ifBlank { "30s" })
            } else {
                null
            }

            return ZivUdpConfig(
                host = host.removeSurrounding("[", "]"),
                portSpec = ranges.joinToString(",") {
                    if (it.first == it.last) it.first.toString()
                    else "${it.first}-${it.last}"
                },
                portRanges = ranges,
                auth = auth,
                obfsPassword = obfs,
                serverName = serverName,
                allowInsecure = insecure,
                hopIntervalSeconds = interval
            )
        }

        fun parsePortRanges(value: String): List<PortRange> {
            require(value.isNotBlank()) { "ZIVUDP: port UDP manquant" }
            val parsed = value.split(',').map { token ->
                val match = PORT_TOKEN.matchEntire(token.trim())
                    ?: throw IllegalArgumentException("ZIVUDP: plage de ports invalide")
                val first = match.groupValues[1].toIntOrNull()
                    ?: throw IllegalArgumentException("ZIVUDP: port invalide")
                val last = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: first
                PortRange(first, last)
            }
            require(parsed.isNotEmpty()) { "ZIVUDP: aucun port valide" }
            require(parsed.sumOf { it.count } <= 14000) {
                "ZIVUDP: plage trop large (maximum 14000 ports)"
            }
            val sorted = parsed.sortedBy { it.first }
            for (index in 1 until sorted.size) {
                require(sorted[index].first > sorted[index - 1].last) {
                    "ZIVUDP: ports dupliqués ou plages qui se chevauchent"
                }
            }
            return sorted
        }

        private fun parseHopInterval(value: String): Int {
            val match = DURATION.matchEntire(value.trim())
                ?: throw IllegalArgumentException("ZIVUDP: hop_interval invalide")
            val amount = match.groupValues[1].toLongOrNull()
                ?: throw IllegalArgumentException("ZIVUDP: hop_interval invalide")
            val millis = when (match.groupValues[2]) {
                "ms" -> amount
                "s" -> amount * 1000L
                "m" -> amount * 60_000L
                else -> error("Unsupported duration unit")
            }
            require(millis in 1000L..3_600_000L) {
                "ZIVUDP: hop_interval doit être compris entre 1 seconde et 60 minutes"
            }
            return (millis / 1000L).toInt()
        }
    }
}
