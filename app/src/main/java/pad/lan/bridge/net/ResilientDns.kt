package pad.lan.bridge.net

import okhttp3.Dns
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Uses the phone's resolver first. If that returns no address, asks public
 * resolvers directly so a bad Wi-Fi DNS reply cannot block sign-in.
 */
internal class ResilientDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        try {
            val found = Dns.SYSTEM.lookup(hostname)
            if (found.isNotEmpty()) return found
        } catch (_: UnknownHostException) {
        }
        val found = PublicDns.resolve(hostname)
        if (found.isNotEmpty()) return found
        throw UnknownHostException("Unable to resolve host \"$hostname\": No address associated with hostname")
    }
}

internal object PublicDns {
    private val servers = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")

    fun resolve(hostname: String): List<InetAddress> {
        val found = LinkedHashSet<InetAddress>()
        for (server in servers) {
            try {
                found.addAll(ask(server, hostname, TYPE_A))
                found.addAll(ask(server, hostname, TYPE_AAAA))
            } catch (_: Exception) {
            }
            if (found.isNotEmpty()) return found.toList()
        }
        return emptyList()
    }

    private fun ask(server: String, hostname: String, type: Int): List<InetAddress> {
        val query = dnsQuery(hostname, type)
        DatagramSocket().use { socket ->
            socket.soTimeout = 2_000
            val packet = DatagramPacket(query, query.size, InetAddress.getByName(server), 53)
            socket.send(packet)
            val buffer = ByteArray(512)
            val incoming = DatagramPacket(buffer, buffer.size)
            socket.receive(incoming)
            return parseDnsMessage(buffer.copyOf(incoming.length))
        }
    }
}

internal fun dnsQuery(hostname: String, type: Int, id: Int = 1): ByteArray {
    val name = encodeDnsName(hostname)
    val packet = ByteArray(12 + name.size + 4)
    packet[0] = (id shr 8).toByte()
    packet[1] = id.toByte()
    packet[2] = 0x01
    packet[5] = 1
    name.copyInto(packet, 12)
    val at = 12 + name.size
    packet[at] = (type shr 8).toByte()
    packet[at + 1] = type.toByte()
    packet[at + 3] = 1
    return packet
}

internal fun parseDnsMessage(packet: ByteArray): List<InetAddress> {
    if (packet.size < 12) return emptyList()
    val flags = ((packet[2].toInt() and 0xff) shl 8) or (packet[3].toInt() and 0xff)
    if (flags and 0xF != 0) return emptyList()
    if (flags and 0x0200 != 0) return emptyList()
    val questions = u16(packet, 4)
    val answers = u16(packet, 6)
    var offset = 12
    repeat(questions) {
        offset = skipDnsName(packet, offset)
        offset += 4
    }
    val found = ArrayList<InetAddress>()
    repeat(answers) {
        if (offset + 12 > packet.size) return found
        offset = skipDnsName(packet, offset)
        val type = u16(packet, offset)
        val length = u16(packet, offset + 8)
        val data = offset + 10
        if (data + length > packet.size) return found
        if (type == TYPE_A && length == 4) {
            found.add(InetAddress.getByAddress(packet.copyOfRange(data, data + 4)))
        } else if (type == TYPE_AAAA && length == 16) {
            found.add(InetAddress.getByAddress(packet.copyOfRange(data, data + 16)))
        }
        offset = data + length
    }
    return found
}

private fun encodeDnsName(hostname: String): ByteArray {
    val out = ArrayList<Byte>()
    for (label in hostname.trim('.').split('.')) {
        val bytes = label.toByteArray(Charsets.US_ASCII)
        out.add(bytes.size.toByte())
        bytes.forEach { out.add(it) }
    }
    out.add(0)
    return out.toByteArray()
}

private fun skipDnsName(packet: ByteArray, start: Int): Int {
    var pos = start
    var jumps = 0
    var end = start
    while (pos < packet.size && jumps < 16) {
        val len = packet[pos].toInt() and 0xff
        if (len == 0) return maxOf(end, pos + 1)
        if (len and 0xC0 == 0xC0) return maxOf(end, pos + 2)
        pos += 1 + len
        end = pos
        jumps++
    }
    return end
}

private fun u16(packet: ByteArray, offset: Int): Int {
    return ((packet[offset].toInt() and 0xff) shl 8) or (packet[offset + 1].toInt() and 0xff)
}

private const val TYPE_A = 1
private const val TYPE_AAAA = 28
