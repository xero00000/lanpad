package pad.lan.bridge.net

import org.junit.Assert.assertEquals
import org.junit.Test

class PublicDnsTest {
    @Test
    fun compressedAnswerYieldsTheAddress() {
        val query = dnsQuery("login.microsoftonline.com", 1, id = 7)
        val packet = query.copyOf(query.size + 16)
        packet[2] = 0x81.toByte()
        packet[3] = 0x80.toByte()
        packet[7] = 1
        var at = query.size
        packet[at++] = 0xC0.toByte()
        packet[at++] = 12
        packet[at++] = 0
        packet[at++] = 1
        packet[at++] = 0
        packet[at++] = 1
        at += 4
        packet[at++] = 0
        packet[at++] = 4
        packet[at++] = 20
        packet[at++] = 190.toByte()
        packet[at++] = 157.toByte()
        packet[at] = 2
        val addresses = parseDnsMessage(packet)
        assertEquals(1, addresses.size)
        assertEquals("20.190.157.2", addresses[0].hostAddress)
    }

    @Test
    fun errorCodeYieldsNoAddress() {
        val packet = dnsQuery("login.microsoftonline.com", 1)
        packet[2] = 0x81.toByte()
        packet[3] = 0x83.toByte()
        assertEquals(0, parseDnsMessage(packet).size)
    }
}
