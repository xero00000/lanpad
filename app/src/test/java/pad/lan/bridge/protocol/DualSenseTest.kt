package pad.lan.bridge.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DualSenseTest {
    @Test
    fun vibrationPacketReadsFourMotorsAndTiming() {
        val packet = ByteArray(13)
        packet[0] = 128.toByte()
        packet[4] = 80
        packet[5] = 40
        packet[6] = 100
        packet[7] = 0
        packet[8] = 0xE8.toByte()
        packet[9] = 0x03
        packet[10] = 50
        packet[12] = 2
        val vibe = DualSense.vibration(packet)
        assertEquals(80, vibe?.leftMotor)
        assertEquals(40, vibe?.rightMotor)
        assertEquals(100, vibe?.leftTrigger)
        assertEquals(0, vibe?.rightTrigger)
        assertEquals(1000, vibe?.durationMs)
        assertEquals(50, vibe?.delayMs)
        assertEquals(2, vibe?.repeat)
    }

    @Test
    fun otherInputPacketsAreLeftAlone() {
        assertNull(DualSense.vibration(ByteArray(13)))
        assertNull(DualSense.vibration(byteArrayOf(128.toByte())))
    }

    @Test
    fun usbOutputPlacesMotorsAndTriggerEffects() {
        val report = DualSense.usbOutput(
            DualSense.Vibration(leftMotor = 100, rightMotor = 50, leftTrigger = 0, rightTrigger = 100),
        )
        assertEquals(48, report.size)
        assertEquals(0x02, report[0].toInt() and 0xff)
        assertEquals(0x0F, report[1].toInt() and 0xff)
        assertEquals(127, report[3].toInt() and 0xff)
        assertEquals(255, report[4].toInt() and 0xff)
        assertEquals(0x26, report[11].toInt() and 0xff)
        assertEquals(0xFF, report[12].toInt() and 0xff)
        assertEquals(0x03, report[13].toInt() and 0xff)
        assertEquals(0xFF, report[14].toInt() and 0xff)
        assertEquals(0xFF, report[15].toInt() and 0xff)
        assertEquals(0xFF, report[16].toInt() and 0xff)
        assertEquals(0x3F, report[17].toInt() and 0xff)
        assertEquals(40, report[20].toInt() and 0xff)
        assertEquals(0x05, report[22].toInt() and 0xff)
        assertEquals(0, report[23].toInt() and 0xff)
    }

    @Test
    fun fullStrengthUsesEveryTriggerZone() {
        val effect = DualSense.triggerEffect(100)
        assertEquals(0x26, effect[0].toInt() and 0xff)
        val packed = (effect[3].toInt() and 0xff) or
            ((effect[4].toInt() and 0xff) shl 8) or
            ((effect[5].toInt() and 0xff) shl 16) or
            ((effect[6].toInt() and 0xff) shl 24)
        assertEquals(0x3FFFFFFF, packed)
        assertEquals(0x05, DualSense.triggerEffect(0)[0].toInt() and 0xff)
    }

    @Test
    fun inputReportMapsFaceButtonsSticksAndTriggers() {
        val report = ByteArray(64)
        report[0] = 0x01
        report[1] = 128.toByte()
        report[2] = 0
        report[3] = 255.toByte()
        report[4] = 128.toByte()
        report[5] = 255.toByte()
        report[6] = 0
        report[8] = 0x20
        report[9] = 0x01
        report[10] = 0x01
        val sample = DualSense.sample(report)
        assertEquals(InputReport.A or InputReport.UP or InputReport.LB or InputReport.NEXUS, sample?.buttons)
        assertEquals(0, sample?.lx)
        assertEquals(32767, sample?.ly)
        assertEquals(32767, sample?.rx)
        assertEquals(0, sample?.ry)
        assertEquals(65535, sample?.lt)
        assertEquals(0, sample?.rt)
    }

    @Test
    fun squareAndNeutralHatStayOffTheDpad() {
        val report = ByteArray(11)
        report[0] = 0x01
        report[1] = 128.toByte()
        report[2] = 128.toByte()
        report[3] = 128.toByte()
        report[4] = 128.toByte()
        report[8] = 0x18
        val sample = DualSense.sample(report)
        assertTrue(sample?.buttons == InputReport.X)
        assertEquals(0, sample?.lx)
        assertEquals(0, sample?.ly)
    }

    @Test
    fun knownPadsAreTheUsbIds() {
        assertTrue(DualSense.isPad(0x054C, 0x0CE6))
        assertTrue(DualSense.isPad(0x054C, 0x0DF2))
        assertTrue(!DualSense.isPad(0x045E, 0x0B12))
    }
}
