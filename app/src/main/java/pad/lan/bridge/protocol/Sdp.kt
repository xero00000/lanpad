package pad.lan.bridge.protocol

import java.net.InetAddress

/**
 * Shape an offer the console will accept: Opus sendrecv, H.264 recvonly.
 * Marking picture or sound inactive makes the console return an empty answer.
 * Data-channel sections are left as they are.
 */
fun consoleOffer(sdp: String): String {
    val nl = if (sdp.contains("\r\n")) "\r\n" else "\n"
    val lines = sdp.split(nl)
    val result = ArrayList<String>(lines.size)
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        if (line.startsWith("m=audio") || line.startsWith("m=video")) {
            val video = line.startsWith("m=video")
            val section = ArrayList<String>()
            section.add(line)
            index++
            while (index < lines.size && !lines[index].startsWith("m=")) {
                section.add(lines[index])
                index++
            }
            result.addAll(if (video) shapeVideo(section) else shapeAudio(section))
        } else {
            result.add(line)
            index++
        }
    }
    return result.joinToString(nl)
}

private fun shapeAudio(section: List<String>): List<String> {
    val pt = payloadTypes(section, "opus/").firstOrNull() ?: "111"
    val kept = keepCodecLines(replacePayloads(section, listOf(pt)), setOf(pt))
        .filter { !it.startsWith("a=fmtp:$pt") }
    val directed = withDirection(kept, "sendrecv").toMutableList()
    val rtpmapAt = directed.indexOfFirst { it.startsWith("a=rtpmap:$pt ") || it.startsWith("a=rtpmap:$pt\t") }
    val fmtp = "a=fmtp:$pt minptime=10;useinbandfec=1;stereo=1"
    if (rtpmapAt < 0) {
        directed.add("a=rtpmap:$pt opus/48000/2")
        directed.add(fmtp)
    } else {
        directed.add(rtpmapAt + 1, fmtp)
    }
    return directed
}

private fun shapeVideo(section: List<String>): List<String> {
    val pts = payloadTypes(section, "H264/")
    val base = if (pts.isEmpty()) {
        section
    } else {
        keepCodecLines(replacePayloads(section, pts), pts.toSet()).filter {
            !it.startsWith("a=ssrc") && !it.startsWith("a=msid")
        }
    }
    return withDirection(base, "recvonly")
}

private fun payloadTypes(section: List<String>, codecPrefix: String): List<String> {
    val pattern = Regex("""^a=rtpmap:(\d+)\s+(\S+)""", RegexOption.IGNORE_CASE)
    return section.mapNotNull { line ->
        val match = pattern.find(line) ?: return@mapNotNull null
        if (match.groupValues[2].startsWith(codecPrefix, ignoreCase = true)) match.groupValues[1] else null
    }
}

private fun replacePayloads(section: List<String>, payloads: List<String>): List<String> {
    val parts = section.first().trim().split(Regex("\\s+"))
    val header = if (parts.size < 3) section.first() else (parts.take(3) + payloads).joinToString(" ")
    return listOf(header) + section.drop(1)
}

private fun keepCodecLines(section: List<String>, payloadTypes: Set<String>): List<String> {
    return section.filter { line ->
        val head = line.substringBefore(":")
        if (head != "a=rtpmap" && head != "a=fmtp" && head != "a=rtcp-fb") return@filter true
        line.substringAfter(":").takeWhile { it.isDigit() } in payloadTypes
    }
}

private fun withDirection(section: List<String>, direction: String): List<String> {
    val out = ArrayList<String>(section.size + 1)
    var seen = false
    for (line in section) {
        if (line == "a=sendrecv" || line == "a=sendonly" || line == "a=recvonly" || line == "a=inactive") {
            if (!seen) out.add("a=$direction")
            seen = true
        } else {
            out.add(line)
        }
    }
    if (!seen) out.add("a=$direction")
    return out
}

/**
 * A Teredo address hides the console's home IPv4 address. Return that
 * address and the mapped port so ICE can stay on the LAN.
 */
fun teredoHost(address: String): Pair<String, Int>? {
    val ip = try {
        InetAddress.getByName(address)
    } catch (_: Exception) {
        return null
    }
    val bytes = ip.address
    if (bytes.size != 16 || bytes[0] != 0x20.toByte() || bytes[1] != 0x01.toByte() ||
        bytes[2] != 0.toByte() || bytes[3] != 0.toByte()
    ) {
        return null
    }
    val v4 = InetAddress.getByAddress(
        byteArrayOf(
            (bytes[12].toInt() xor 0xff).toByte(),
            (bytes[13].toInt() xor 0xff).toByte(),
            (bytes[14].toInt() xor 0xff).toByte(),
            (bytes[15].toInt() xor 0xff).toByte(),
        ),
    ).hostAddress ?: return null
    val port = (((bytes[10].toInt() and 0xff) shl 8) or (bytes[11].toInt() and 0xff)) xor 0xffff
    return v4 to port
}

fun extraLanCandidates(candidateLine: String): List<String> {
    val fields = candidateLine.trim().removePrefix("a=").split(Regex("\\s+"))
    if (fields.size <= 5) return emptyList()
    val mapped = teredoHost(fields[4]) ?: return emptyList()
    val (ip, port) = mapped
    if (ip == "0.0.0.0" || port !in 1..65535) return emptyList()
    return listOf(
        "candidate:10 1 udp 2130706431 $ip 9002 typ host",
        "candidate:11 1 udp 2130706431 $ip $port typ host",
    )
}

private val ipv4Literal = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")

/** The console cannot resolve an mDNS host name. Put the phone's LAN address in its place. */
fun preferLanHosts(sdp: String, ipv4: String): String {
    if (!ipv4.matches(ipv4Literal)) return sdp
    val nl = if (sdp.contains("\r\n")) "\r\n" else "\n"
    return sdp.split(nl).joinToString(nl) { rewriteHostLine(it, ipv4) }
}

fun rewriteHostLine(line: String, ipv4: String): String {
    if (!ipv4.matches(ipv4Literal)) return line
    val prefix = if (line.trimStart().startsWith("a=")) "a=" else ""
    val body = line.trim().removePrefix("a=")
    if (!body.startsWith("candidate:")) return line
    val parts = body.split(Regex("\\s+")).toMutableList()
    if (parts.size < 8 || !parts[7].equals("host", ignoreCase = true)) return line
    val address = parts[4]
    if (address.contains(':') || ipv4Literal.matches(address)) return line
    parts[4] = ipv4
    return prefix + parts.joinToString(" ")
}

fun hasLanHost(sdp: String): Boolean {
    return sdp.split(Regex("""\r?\n""")).any { line ->
        val parts = line.trim().removePrefix("a=").split(Regex("\\s+"))
        parts.size >= 8 &&
            parts[0].startsWith("candidate:") &&
            parts[7].equals("host", ignoreCase = true) &&
            ipv4Literal.matches(parts[4]) &&
            parts[4] != "0.0.0.0"
    }
}

fun iceUfrag(sdp: String): String =
    Regex("""a=ice-ufrag:(\S+)""").find(sdp)?.groupValues?.get(1).orEmpty()

/** Libwebrtc aborts the process on an uppercase protocol or an empty address. */
fun normalizeCandidate(line: String): String? {
    val trimmed = line.trim().removePrefix("a=")
    if (!trimmed.startsWith("candidate:")) return null
    val parts = trimmed.split(Regex("\\s+"))
    if (parts.size < 8) return null
    val protocol = parts[2].lowercase()
    if (protocol != "udp" && protocol != "tcp") return null
    val port = parts[5].toIntOrNull() ?: return null
    if (port !in 1..65535) return null
    val ip = parts[4]
    if (ip.isBlank() || ip == "0.0.0.0" || ip == "::") return null
    val copy = parts.toMutableList()
    copy[2] = protocol
    return copy.joinToString(" ")
}
