package com.frankdev.xxxcorevpn.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class XxxUdpCustomConfigTest {
    private fun valid(server: String = "173.214.164.104:1-65535") =
        XxxUdpCustomConfig(
            serverHostPort = server,
            username = "test-user",
            password = "test-password"
        )

    @Test fun acceptsHttpCustomServerHostPortRange() {
        assertEquals("173.214.164.104:1-65535", valid().validate().serverHostPort)
    }

    @Test fun acceptsPortListsAndRanges() {
        assertEquals("vpn.example.net:53,443,10000-20000",
            valid("vpn.example.net:53,443,10000-20000").validate().serverHostPort)
    }

    @Test fun acceptsIpv6InBrackets() {
        assertEquals("[2001:db8::1]:36712",
            valid("[2001:db8::1]:36712").validate().serverHostPort)
    }

    @Test fun normalizesInternationalHostnames() {
        assertEquals("xn--tst-qla.example:443",
            valid("täst.example:443").validate().serverHostPort)
    }

    @Test fun rejectsMalformedServerAndPorts() {
        listOf("", "host", "bad host:443", "999.1.1.1:443", "host:0",
            "host:65536", "host:100-10", "host:53,,80", "2001:db8::1:443",
            "[not-ipv6]:443").forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { valid(value).validate() }
        }
    }

    @Test fun rejectsMissingCredentials() {
        assertThrows(IllegalArgumentException::class.java) { valid().copy(username = "").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid().copy(password = "").validate() }
    }
}
