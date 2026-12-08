package com.frankdev.xxxcorevpn.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class XxxUdpCustomConfigTest {
    private fun valid(host: String = "173.214.164.104", ports: String = "1-65535") =
        XxxUdpCustomConfig(
            serverHost = host,
            serverPorts = ports,
            username = "test-user",
            password = "test-password"
        )

    @Test fun acceptsIpv4AndFullPortRange() {
        val config = valid().validate()
        assertEquals("173.214.164.104", config.serverHost)
        assertEquals("1-65535", config.serverPorts)
        assertNull(config.sni)
    }

    @Test fun acceptsHostnameAndNormalizesIdn() {
        val config = valid(host = "täst.example").validate()
        assertEquals("xn--tst-qla.example", config.serverHost)
    }

    @Test fun acceptsIpv6Literal() {
        assertEquals("2001:db8::1", valid(host = "2001:db8::1").validate().serverHost)
    }

    @Test fun rejectsInvalidHostAndPorts() {
        assertThrows(IllegalArgumentException::class.java) { valid(host = "bad host").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(ports = "0-65535").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(ports = "65536").validate() }
        assertThrows(IllegalArgumentException::class.java) { valid(ports = "100-10").validate() }
    }

    @Test fun rejectsMissingCredentialsAndInvalidSni() {
        assertThrows(IllegalArgumentException::class.java) {
            valid().copy(username = "").validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            valid().copy(password = "").validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            valid().copy(sni = "not a hostname").validate()
        }
    }
}
