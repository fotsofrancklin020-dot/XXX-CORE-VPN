package com.frankdev.xxxcorevpn.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class XxxUdpCustomConfigTest {
    private fun valid(host: String = "173.214.164.104", range: String = "1-65535", listener: Int = 36712) =
        XxxUdpCustomConfig(
            serverHost = host,
            listenerPort = listener,
            portRange = range,
            username = "test-user",
            password = "test-password"
        )

    @Test fun separatesListenerPortFromForwardedPortRange() {
        val config = valid().validate()
        assertEquals(36712, config.listenerPort)
        assertEquals("1-65535", config.portRange)
    }

    @Test fun acceptsExplicitListenerPortAndPortList() {
        val config = valid(range = "53,443,10000-20000", listener = 5300).validate()
        assertEquals(5300, config.listenerPort)
        assertEquals("53,443,10000-20000", config.portRange)
    }

    @Test fun acceptsHostnameAndNormalizesIdn() {
        assertEquals("xn--tst-qla.example", valid(host = "täst.example").validate().serverHost)
    }

    @Test fun acceptsIpv6Literal() {
        assertEquals("2001:db8::1", valid(host = "2001:db8::1").validate().serverHost)
    }

    @Test fun rejectsInvalidHostListenerAndRanges() {
        assertThrows(IllegalArgumentException::class.java) { valid(host = "bad host").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(listener = 0).validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(listener = 65536).validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(range = "0-65535").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(range = "65536").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(range = "100-10").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(range = "53,,80").validate() }
    }

    @Test fun rejectsMissingCredentials() {
        assertThrows(IllegalArgumentException::class.java) { valid().copy(username = "").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid().copy(password = "").validate() }
    }
}
