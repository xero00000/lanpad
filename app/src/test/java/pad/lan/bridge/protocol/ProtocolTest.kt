package pad.lan.bridge.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    @Test
    fun gamepadReportPlacesButtonsSticksAndPhysicality() {
        val frame = InputReport.gamepadFrame(
            buttons = InputReport.A,
            lx = 32767,
            ly = 0,
            rx = 0,
            ry = -32767,
            lt = 65535,
            rt = 0,
        )
        val report = InputReport.report(sequence = 1, elapsedMs = 0.0, frame = frame)
        assertEquals(38, report.size)
        assertEquals(2, report[0].toInt() and 0xff)
        assertEquals(0, report[1].toInt() and 0xff)
        assertEquals(1, report[2].toInt() and 0xff)
        assertEquals(1, report[14].toInt() and 0xff)
        assertEquals(0, report[15].toInt() and 0xff)
        assertEquals(0x10, report[16].toInt() and 0xff)
        assertEquals(0xff, report[18].toInt() and 0xff)
        assertEquals(0x7f, report[19].toInt() and 0xff)
        assertEquals(0x01, report[24].toInt() and 0xff)
        assertEquals(0x80, report[25].toInt() and 0xff)
        assertEquals(0xff, report[26].toInt() and 0xff)
        assertEquals(0xff, report[27].toInt() and 0xff)
        assertEquals(0x01, report[30].toInt() and 0xff)
        assertEquals(0x00, report[31].toInt() and 0xff)
        assertEquals(0x00, report[34].toInt() and 0xff)
        assertEquals(0x01, report[37].toInt() and 0xff)
    }

    @Test
    fun selectAndStartBecomeTheGuideButton() {
        val frame = InputReport.gamepadFrame(
            buttons = InputReport.VIEW or InputReport.MENU or InputReport.A,
            lx = 0, ly = 0, rx = 0, ry = 0, lt = 0, rt = 0,
        )
        val buttons = (frame[1].toInt() and 0xff) or ((frame[2].toInt() and 0xff) shl 8)
        assertTrue(buttons and InputReport.NEXUS != 0)
        assertTrue(buttons and InputReport.A != 0)
        assertEquals(0, buttons and InputReport.VIEW)
        assertEquals(0, buttons and InputReport.MENU)
    }

    @Test
    fun stickUpIsPositiveOnTheWire() {
        assertEquals(32767, InputReport.stick(androidAxis = -1f, upIsPositive = true))
        assertEquals(-32767, InputReport.stick(androidAxis = 1f, upIsPositive = true))
        assertEquals(0, InputReport.stick(androidAxis = 0.02f, upIsPositive = true))
    }

    @Test
    fun consoleOfferKeepsOpusAndH264ForTheConsole() {
        val sdp = """
            v=0
            m=audio 9 UDP/TLS/RTP/SAVPF 111 63 0
            a=inactive
            a=mid:0
            a=rtpmap:111 opus/48000/2
            a=fmtp:111 minptime=10;useinbandfec=1
            a=rtcp-fb:111 transport-cc
            a=rtpmap:63 red/48000/2
            a=fmtp:63 111/111
            a=rtpmap:0 PCMU/8000
            m=video 9 UDP/TLS/RTP/SAVPF 96 97 98
            a=inactive
            a=mid:1
            a=rtpmap:96 VP8/90000
            a=rtcp-fb:96 nack
            a=rtpmap:97 rtx/90000
            a=fmtp:97 apt=96
            a=rtpmap:98 H264/90000
            a=fmtp:98 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f
            a=ssrc:1 cname:x
            m=application 9 UDP/DTLS/SCTP webrtc-datachannel
            a=sctp-port:5000
            a=mid:2
        """.trimIndent().replace("\n", "\r\n")
        val shaped = consoleOffer(sdp)
        assertTrue(shaped.contains("m=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"))
        assertTrue(shaped.contains("a=sendrecv"))
        assertTrue(shaped.contains("a=rtpmap:111 opus/48000/2"))
        assertTrue(shaped.contains("a=fmtp:111 minptime=10;useinbandfec=1;stereo=1"))
        assertTrue(!shaped.contains("red/48000"))
        assertTrue(!shaped.contains("PCMU"))
        assertTrue(shaped.contains("m=video 9 UDP/TLS/RTP/SAVPF 98\r\n"))
        assertTrue(shaped.contains("a=recvonly"))
        assertTrue(shaped.contains("a=rtpmap:98 H264/90000"))
        assertTrue(!shaped.contains("VP8"))
        assertTrue(!shaped.contains("rtx/90000"))
        assertTrue(!shaped.contains("a=ssrc:"))
        assertTrue(!shaped.contains("a=inactive"))
        assertTrue(shaped.contains("m=application 9 UDP/DTLS/SCTP webrtc-datachannel"))
    }

    @Test
    fun mdnsHostBecomesTheLanAddress() {
        val sdp = "a=candidate:1 1 udp 2122260223 abcd.local 53422 typ host generation 0\r\n" +
            "a=candidate:2 1 udp 2122260223 10.0.0.8 53422 typ host\r\n" +
            "a=candidate:3 1 udp 2122260223 2001:db8::1 53422 typ host\r\n"
        val shaped = preferLanHosts(sdp, "192.168.1.20")
        assertTrue(shaped.contains("a=candidate:1 1 udp 2122260223 192.168.1.20 53422 typ host generation 0"))
        assertTrue(shaped.contains("10.0.0.8"))
        assertTrue(shaped.contains("2001:db8::1"))
        assertTrue(hasLanHost(shaped))
        assertEquals("u1", iceUfrag("a=ice-ufrag:u1\r\n"))
        assertEquals(
            "candidate:1 1 udp 1 10.0.0.2 9 typ host",
            rewriteHostLine("candidate:1 1 udp 1 phone.local 9 typ host", "10.0.0.2"),
        )
    }

    @Test
    fun teredoCandidateBecomesALanAddress() {
        val host = teredoHost("2001:0:0:0:0:0:ffff:ffff")
        assertEquals("0.0.0.0", host?.first)
        assertEquals(65535, host?.second)
        assertEquals(0, extraLanCandidates("candidate:1 1 UDP 1 2001:0:0:0:0:0:ffff:ffff 12345 typ host").size)
        val extras = extraLanCandidates("candidate:1 1 UDP 2122260223 2001:0:0:0:0:dcd5:3f57:feeb 12345 typ host")
        assertEquals(2, extras.size)
        assertTrue(extras[0].contains("192.168.1.20"))
        assertTrue(extras[0].contains(" udp "))
        assertEquals(
            "candidate:1 1 udp 2122260223 192.168.1.8 9002 typ host",
            normalizeCandidate("candidate:1 1 UDP 2122260223 192.168.1.8 9002 typ host"),
        )
        assertEquals(null, normalizeCandidate("candidate:1 1 UDP 1 0.0.0.0 9 typ host"))
    }
}
