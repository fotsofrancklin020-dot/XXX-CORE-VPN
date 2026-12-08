package com.frankdev.xxxcorevpn.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * Converts the app's sing-box-style VMess outbound into an Xray-core JSON
 * configuration exposing a loopback SOCKS5 inbound for the Android TUN bridge.
 *
 * This does not create a TUN or forward packets. The SOCKS inbound is reachable
 * only from localhost to prevent accidentally exposing a proxy on the LAN.
 */
object XxxXrayConfigBuilder {
    const val SOCKS_HOST = "127.0.0.1"
    const val SOCKS_PORT = 10808

    fun buildVmess(outboundJson: String): String {
        val outbound = JSONObject(outboundJson)
        require(outbound.optString("type").equals("vmess", ignoreCase = true)) {
            "XXX-CORE Xray v1 prend uniquement VMess en charge"
        }

        val server = outbound.optString("server").trim()
        val port = outbound.optInt("server_port", -1)
        val uuid = outbound.optString("uuid").trim()
        require(server.isNotBlank()) { "Adresse du serveur VMess absente" }
        require(port in 1..65535) { "Port VMess invalide" }
        require(UUID_PATTERN.matches(uuid)) { "UUID VMess invalide" }

        val alterId = outbound.optInt("alter_id", 0)
        require(alterId >= 0) { "Alter ID invalide" }
        val security = outbound.optString("security", "auto").ifBlank { "auto" }
        require(security in ALLOWED_SECURITY) { "Sécurité VMess non prise en charge : $security" }

        val user = JSONObject()
            .put("id", uuid)
            .put("alterId", alterId)
            .put("security", security)

        val vmess = JSONObject()
            .put("protocol", "vmess")
            .put("tag", "xxx-vmess")
            .put("settings", JSONObject().put(
                "vnext",
                JSONArray().put(
                    JSONObject()
                        .put("address", server)
                        .put("port", port)
                        .put("users", JSONArray().put(user))
                )
            ))
            .put("streamSettings", buildStreamSettings(outbound))

        val blocked = JSONObject()
            .put("tag", "blocked")
            .put("protocol", "blackhole")
            .put("settings", JSONObject())

        val socksInbound = JSONObject()
            .put("tag", "xxx-socks")
            .put("listen", SOCKS_HOST)
            .put("port", SOCKS_PORT)
            .put("protocol", "socks")
            .put("settings", JSONObject()
                .put("auth", "noauth")
                .put("udp", true)
                .put("ip", SOCKS_HOST))

        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("stats", JSONObject())
            .put("policy", JSONObject()
                .put("levels", JSONObject().put("0", JSONObject()
                    .put("statsUserUplink", true)
                    .put("statsUserDownlink", true)))
                .put("system", JSONObject()
                    .put("statsInboundUplink", true)
                    .put("statsInboundDownlink", true)
                    .put("statsOutboundUplink", true)
                    .put("statsOutboundDownlink", true)))
            .put("inbounds", JSONArray().put(socksInbound))
            // VMess is the only outbound: no direct fallback that could leak traffic.
            .put("outbounds", JSONArray().put(vmess).put(blocked))
            .put("routing", JSONObject().put("domainStrategy", "AsIs")
                .put("rules", JSONArray()))
            .toString()
    }

    private fun buildStreamSettings(outbound: JSONObject): JSONObject {
        val result = JSONObject()
        val transport = outbound.optJSONObject("transport") ?: JSONObject()
        val type = transport.optString("type", "tcp").ifBlank { "tcp" }
        require(type in ALLOWED_TRANSPORTS) {
            "Transport VMess non pris en charge par XXX-CORE : $type"
        }
        result.put("network", if (type == "httpupgrade") "httpupgrade" else type)

        when (type) {
            "ws" -> {
                val ws = JSONObject()
                val path = transport.optString("path")
                if (path.isNotBlank()) ws.put("path", path)
                val headers = transport.optJSONObject("headers") ?: JSONObject()
                if (headers.length() > 0) ws.put("headers", headers)
                result.put("wsSettings", ws)
            }
            "grpc" -> {
                val grpc = JSONObject()
                val serviceName = transport.optString("service_name")
                if (serviceName.isNotBlank()) grpc.put("serviceName", serviceName)
                grpc.put("multiMode", false)
                result.put("grpcSettings", grpc)
            }
            "httpupgrade" -> {
                val upgrade = JSONObject()
                val path = transport.optString("path")
                if (path.isNotBlank()) upgrade.put("path", path)
                val host = transport.optJSONObject("headers")
                    ?.optString("Host").orEmpty()
                if (host.isNotBlank()) upgrade.put("host", host)
                result.put("httpupgradeSettings", upgrade)
            }
            "http" -> {
                val http = JSONObject()
                val path = transport.optString("path")
                if (path.isNotBlank()) http.put("path", path)
                val hosts = transport.optJSONArray("host")
                if (hosts != null) {
                    http.put("host", hosts)
                } else {
                    val host = transport.optString("host")
                    if (host.isNotBlank()) http.put("host", JSONArray().put(host))
                }
                result.put("httpSettings", http)
            }
        }

        val tls = outbound.optJSONObject("tls")
        if (tls?.optBoolean("enabled", false) == true) {
            result.put("security", "tls")
            val tlsSettings = JSONObject()
            val serverName = tls.optString("server_name")
            if (serverName.isNotBlank()) tlsSettings.put("serverName", serverName)
            tlsSettings.put("allowInsecure", tls.optBoolean("insecure", false))
            val alpn = tls.optJSONArray("alpn")
            if (alpn != null && alpn.length() > 0) tlsSettings.put("alpn", alpn)
            val fingerprint = tls.optJSONObject("utls")?.optString("fingerprint").orEmpty()
            if (fingerprint.isNotBlank()) {
                tlsSettings.put("fingerprint", fingerprint)
                tlsSettings.put("allowInsecure", tls.optBoolean("insecure", false))
            }
            result.put("tlsSettings", tlsSettings)
        } else {
            result.put("security", "none")
        }
        return result
    }

    private val UUID_PATTERN = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    )
    private val ALLOWED_SECURITY = setOf(
        "auto", "none", "zero", "aes-128-gcm", "chacha20-poly1305", "aes-128-cfb"
    )
    private val ALLOWED_TRANSPORTS = setOf("tcp", "ws", "http", "grpc", "httpupgrade")
}
