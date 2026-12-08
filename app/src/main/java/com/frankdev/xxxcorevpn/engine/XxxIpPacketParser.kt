package com.frankdev.xxxcorevpn.engine

import java.net.InetAddress

/**
 * Strict, allocation-light IP header parser for packets read from Android TUN.
 *
 * This class only identifies packet metadata. It does not forward, rewrite,
 * fragment, reassemble, or claim delivery of packets.
 */
object XxxIpPacketParser {
    private const val IPV4 = 4
    private const val IPV6 = 6
    private const val MAX_IPV6_EXTENSION_HEADERS = 8

    data class Packet(
        val version: Int,
        val sourceAddress: String,
        val destinationAddress: String,
        /** IPv4 protocol or the final IPv6 next-header value after supported extensions. */
        val transportProtocol: Int,
        val packetLength: Int,
        val headerLength: Int,
        val fragmented: Boolean
    )

    fun parse(data: ByteArray, length: Int = data.size): Packet {
        require(length in 1..data.size) { "Longueur de paquet invalide" }
        return when ((data[0].toInt() ushr 4) and 0x0f) {
            IPV4 -> parseIpv4(data, length)
            IPV6 -> parseIpv6(data, length)
            else -> throw IllegalArgumentException("Version IP non prise en charge")
        }
    }

    private fun parseIpv4(data: ByteArray, length: Int): Packet {
        require(length >= 20) { "En-tête IPv4 tronqué" }
        val headerLength = (data[0].toInt() and 0x0f) * 4
        require(headerLength >= 20 && headerLength <= length) { "IHL IPv4 invalide" }

        val totalLength = u16(data, 2)
        require(totalLength >= headerLength && totalLength <= length) {
            "Longueur totale IPv4 invalide ou paquet tronqué"
        }

        val flagsAndOffset = u16(data, 6)
        val fragmented = (flagsAndOffset and 0x2000) != 0 ||
            (flagsAndOffset and 0x1fff) != 0

        return Packet(
            version = IPV4,
            sourceAddress = InetAddress.getByAddress(data.copyOfRange(12, 16)).hostAddress,
            destinationAddress = InetAddress.getByAddress(data.copyOfRange(16, 20)).hostAddress,
            transportProtocol = data[9].toInt() and 0xff,
            packetLength = totalLength,
            headerLength = headerLength,
            fragmented = fragmented
        )
    }

    private fun parseIpv6(data: ByteArray, length: Int): Packet {
        require(length >= 40) { "En-tête IPv6 tronqué" }
        val payloadLength = u16(data, 4)
        require(payloadLength != 0) { "Paquets IPv6 jumbogrammes non pris en charge" }
        val totalLength = 40 + payloadLength
        require(totalLength <= length) { "Paquet IPv6 tronqué" }

        val source = InetAddress.getByAddress(data.copyOfRange(8, 24)).hostAddress
        val destination = InetAddress.getByAddress(data.copyOfRange(24, 40)).hostAddress
        var nextHeader = data[6].toInt() and 0xff
        var offset = 40
        var fragmented = false
        var extensionCount = 0

        while (nextHeader in SUPPORTED_EXTENSION_HEADERS) {
            require(extensionCount++ < MAX_IPV6_EXTENSION_HEADERS) {
                "Chaîne d'extensions IPv6 trop longue"
            }
            require(offset + 2 <= totalLength) { "Extension IPv6 tronquée" }
            val current = nextHeader
            val following = data[offset].toInt() and 0xff
            val extensionLength = when (current) {
                44 -> 8 // Fragment
                51 -> ((data[offset + 1].toInt() and 0xff) + 2) * 4 // AH
                else -> ((data[offset + 1].toInt() and 0xff) + 1) * 8
            }
            require(extensionLength >= 8 && offset + extensionLength <= totalLength) {
                "Longueur d'extension IPv6 invalide"
            }
            if (current == 44) {
                val fragmentField = u16(data, offset + 2)
                fragmented = (fragmentField and 0xfff8) != 0 ||
                    (fragmentField and 0x0001) != 0
            }
            offset += extensionLength
            nextHeader = following
        }

        return Packet(
            version = IPV6,
            sourceAddress = source,
            destinationAddress = destination,
            transportProtocol = nextHeader,
            packetLength = totalLength,
            headerLength = offset,
            fragmented = fragmented
        )
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xff) shl 8) or
            (data[offset + 1].toInt() and 0xff)

    private val SUPPORTED_EXTENSION_HEADERS = setOf(
        0,  // Hop-by-Hop Options
        43, // Routing
        44, // Fragment
        51, // Authentication Header
        60  // Destination Options
    )
}
