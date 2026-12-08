package com.frankdev.xxxcorevpn.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class XxxXrayConfigBuilderTest {

    @Test
    fun buildsLoopbackSocksAndVmessOutbound() {
        val input = JSONObject()
            .put("type", "vmess")
            .put("server", "vpn.example.net")
            .put("server_port", 443)
            .put("uuid", "123e4567-e89b-12d3-a456-426614174000")
            .put("alter_id", 0)
            .put("security", "auto")
            .put("tls", JSONObject()
                .put("enabled", true)
                .put("server_name", "cdn.example.net")
                .put("alpn", org.json.JSONArray().put("h2").put("http/1.1")))
            .put("transport", JSONObject()
                .put("type", "ws")
                .put("path", "/edge")
                .put("headers", JSONObject().put("Host", "cdn.example.net")))

        val config = JSONObject(XxxXrayConfigBuilder.buildVmess(input.toString()))
        val inbound = config.getJSONArray("inbounds").getJSONObject(0)
        val outbound = config.getJSONArray("outbounds").getJSONObject(0)
        val stream = outbound.getJSONObject("streamSettings")
        val policy = config.getJSONObject("policy").getJSONObject("levels").getJSONObject("0")

        assertEquals("127.0.0.1", inbound.getString("listen"))
        assertEquals(10808, inbound.getInt("port"))
        assertEquals("socks", inbound.getString("protocol"))
        assertEquals("vmess", outbound.getString("protocol"))
        assertTrue(policy.getBoolean("statsOutboundUplink"))
        assertTrue(policy.getBoolean("statsOutboundDownlink"))
        assertEquals("vpn.example.net", outbound.getJSONObject("settings")
            .getJSONArray("vnext").getJSONObject(0).getString("address"))
        assertEquals("ws", stream.getString("network"))
        assertEquals("/edge", stream.getJSONObject("wsSettings").getString("path"))
        assertEquals("tls", stream.getString("security"))
        assertFalse(config.toString().contains("\"listen\":\"0.0.0.0\""))
    }

    @Test
    fun rejectsNonVmessOutbound() {
        val input = JSONObject()
            .put("type", "vless")
            .put("server", "vpn.example.net")
            .put("server_port", 443)
            .put("uuid", "123e4567-e89b-12d3-a456-426614174000")

        assertThrows(IllegalArgumentException::class.java) {
            XxxXrayConfigBuilder.buildVmess(input.toString())
        }
    }

    @Test
    fun rejectsInvalidUuidAndUnsupportedTransport() {
        val invalidUuid = JSONObject()
            .put("type", "vmess")
            .put("server", "vpn.example.net")
            .put("server_port", 443)
            .put("uuid", "not-a-uuid")
        assertThrows(IllegalArgumentException::class.java) {
            XxxXrayConfigBuilder.buildVmess(invalidUuid.toString())
        }

        val unsupportedTransport = JSONObject()
            .put("type", "vmess")
            .put("server", "vpn.example.net")
            .put("server_port", 443)
            .put("uuid", "123e4567-e89b-12d3-a456-426614174000")
            .put("transport", JSONObject().put("type", "kcp"))
        assertThrows(IllegalArgumentException::class.java) {
            XxxXrayConfigBuilder.buildVmess(unsupportedTransport.toString())
        }
    }
}
