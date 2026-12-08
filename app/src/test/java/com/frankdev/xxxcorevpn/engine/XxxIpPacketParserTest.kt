package com.frankdev.xxxcorevpn.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XxxIpPacketParserTest {
    @Test
    fun parsesIpv4TcpPacket() {
        val packet = ipv4(protocol = 6)
        val parsed = XxxIpPacketParser.parse(packet)

        assertEquals(4, parsed.version)
        assertEquals("10.0.0.1", parsed.sourceAddress)
        assertEquals("8.8.8.8", parsed.destinationAddress)
        assertEquals(6, parsed.transportProtocol)
        assertEquals(20, parsed.headerLength)
        assertFalse(parsed.fragmented)
    }

    @Test
    fun detectsIpv4Fragment() {
        val parsed = XxxIpPacketParser.parse(ipv4(protocol = 17, fragmentField = 0x2000))
        assertTrue(parsed.fragmented)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedIpv4Packet() {
        XxxIpPacketParser.parse(ipv4(protocol = 6).copyOf(19))
    }

    @Test
    fun parsesIpv6HopByHopThenUdp() {
        val bytes = ByteArray(48)
        bytes[0] = 0x60
        bytes[4] = 0
        bytes[5] = 8
        bytes[6] = 0 // Hop-by-Hop
        bytes[8] = 0x20
        bytes[24] = 0x20
        bytes[40] = 17 // UDP after extension
        bytes[41] = 0 // 8-byte extension
        val parsed = XxxIpPacketParser.parse(bytes)

        assertEquals(6, parsed.version)
        assertEquals(17, parsed.transportProtocol)
        assertEquals(48, parsed.packetLength)
        assertEquals(48, parsed.headerLength)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedIpv6Packet() {
        val bytes = ByteArray(40)
        bytes[0] = 0x60
        bytes[5] = 8
        XxxIpPacketParser.parse(bytes)
    }

    private fun ipv4(protocol: Int, fragmentField: Int = 0): ByteArray {
        val bytes = ByteArray(20)
        bytes[0] = 0x45
        bytes[2] = 0
        bytes[3] = 20
        bytes[6] = (fragmentField ushr 8).toByte()
        bytes[7] = fragmentField.toByte()
        bytes[9] = protocol.toByte()
        bytes[12] = 10
        bytes[15] = 1
        bytes[16] = 8
        bytes[17] = 8
        bytes[18] = 8
        bytes[19] = 8
        return bytes
    }
}
