package com.frankdev.xxxcorevpn.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class XxxUdpCustomConfigTest {
    @Test fun parsesTheHttpCustomHostAndPortRangeField() {
        val endpoint = XxxUdpCustomConfig.fromServerHostPort("173.214.164.104:1-65535")
        assertEquals("173.214.164.104", endpoint.host)
        assertEquals("1-65535", endpoint.ports)
    }

    @Test fun acceptsCommaSeparatedPortListsAndRanges() {
        val endpoint = XxxUdpCustomConfig.fromServerHostPort("vpn.example.net:53,443,10000-20000")
        assertEquals("vpn.example.net", endpoint.host)
        assertEquals("53,443,10000-20000", endpoint.ports)
    }

    @Test fun acceptsBracketedIpv6() {
        val endpoint = XxxUdpCustomConfig.fromServerHostPort("[2001:db8::1]:36712")
        assertEquals("2001:db8::1", endpoint.host)
        assertEquals("36712", endpoint.ports)
    }

    @Test fun supportsLegacySeparateHostAndPortKeys() {
        val endpoint = XxxUdpCustomConfig.fromServerHostPort("173.214.164.104", "1-65535")
        assertEquals("173.214.164.104", endpoint.host)
        assertEquals("1-65535", endpoint.ports)
    }

    @Test fun validatesAccountFieldsAndRebuildsCombinedInput() {
        val endpoint = XxxUdpCustomConfig.fromServerHostPort("173.214.164.104:1-65535")
        val config = XxxUdpCustomConfig(endpoint.host, endpoint.ports, "demo-user", "demo-password").validate()
        assertEquals("173.214.164.104", config.serverHost)
        assertEquals("1-65535", config.serverPorts)
        assertEquals("173.214.164.104:1-65535", config.toServerHostPort())
    }

    @Test fun rejectsInvalidHostsPortsAndCredentials() {
        listOf("", "host", "bad host:443", "999.1.1.1:443", "host:0",
            "host:65536", "host:100-10", "host:53,,80", "2001:db8::1:443",
            "[not-ipv6]:443").forEach { value ->
            assertThrows(IllegalArgumentException::class.java) {
                XxxUdpCustomConfig.fromServerHostPort(value)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            XxxUdpCustomConfig("173.214.164.104", "443", "", "secret").validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            XxxUdpCustomConfig("173.214.164.104", "443", "user", "").validate()
        }
    }
}
