package pad.lan.bridge.protocol

/**
 * DualSense USB reports and the Xbox remote-play vibration packet.
 * Xbox sends four motor strengths. The trigger values become the official
 * vibration effect on a DualSense plugged in with a data cable.
 */
object DualSense {
    const val VENDOR = 0x054C
    const val PRODUCT = 0x0CE6
    const val PRODUCT_EDGE = 0x0DF2

    const val USB_INPUT_ID = 0x01
    const val USB_OUTPUT_ID = 0x02
    const val XBOX_VIBRATION = 128

    private const val EFFECT_OFF = 0x05
    private const val EFFECT_VIBRATION = 0x26
    private const val FLAG_RUMBLE = 0x01
    private const val FLAG_HAPTICS = 0x02
    private const val FLAG_RIGHT_TRIGGER = 0x04
    private const val FLAG_LEFT_TRIGGER = 0x08
    private const val ZONES = 0x03FF
    private const val FREQUENCY_HZ = 40

    fun isPad(vendorId: Int, productId: Int): Boolean {
        return vendorId == VENDOR && (productId == PRODUCT || productId == PRODUCT_EDGE)
    }

    data class Vibration(
        val leftMotor: Int = 0,
        val rightMotor: Int = 0,
        val leftTrigger: Int = 0,
        val rightTrigger: Int = 0,
        val durationMs: Int = 0,
        val delayMs: Int = 0,
        val repeat: Int = 0,
    )

    data class Sample(
        val buttons: Int,
        val lx: Int,
        val ly: Int,
        val rx: Int,
        val ry: Int,
        val lt: Int,
        val rt: Int,
    )

    fun vibration(packet: ByteArray): Vibration? {
        if (packet.size < 13) return null
        if (packet[0].toInt() and 0xff != XBOX_VIBRATION) return null
        return Vibration(
            leftMotor = percent(packet[4]),
            rightMotor = percent(packet[5]),
            leftTrigger = percent(packet[6]),
            rightTrigger = percent(packet[7]),
            durationMs = u16(packet, 8),
            delayMs = u16(packet, 10),
            repeat = packet[12].toInt() and 0xff,
        )
    }

    /** 48-byte USB output report, id 0x02. Trigger effects sit at bytes 11 and 22. */
    fun usbOutput(vibration: Vibration): ByteArray {
        val report = ByteArray(48)
        report[0] = USB_OUTPUT_ID.toByte()
        report[1] = (FLAG_RUMBLE or FLAG_HAPTICS or FLAG_RIGHT_TRIGGER or FLAG_LEFT_TRIGGER).toByte()
        report[3] = motor(vibration.rightMotor)
        report[4] = motor(vibration.leftMotor)
        triggerEffect(vibration.rightTrigger).copyInto(report, 11)
        triggerEffect(vibration.leftTrigger).copyInto(report, 22)
        return report
    }

    /** USB input report id 0x01. Sticks are 0..255. Buttons follow the HID layout. */
    fun sample(report: ByteArray, length: Int = report.size): Sample? {
        if (length < 11) return null
        if (report[0].toInt() and 0xff != USB_INPUT_ID) return null
        val face = report[8].toInt() and 0xff
        val shoulders = report[9].toInt() and 0xff
        val system = report[10].toInt() and 0xff
        var buttons = directions(face and 0x0f)
        if (face and 0x10 != 0) buttons = buttons or InputReport.X
        if (face and 0x20 != 0) buttons = buttons or InputReport.A
        if (face and 0x40 != 0) buttons = buttons or InputReport.B
        if (face and 0x80 != 0) buttons = buttons or InputReport.Y
        if (shoulders and 0x01 != 0) buttons = buttons or InputReport.LB
        if (shoulders and 0x02 != 0) buttons = buttons or InputReport.RB
        if (shoulders and 0x10 != 0) buttons = buttons or InputReport.VIEW
        if (shoulders and 0x20 != 0) buttons = buttons or InputReport.MENU
        if (shoulders and 0x40 != 0) buttons = buttons or InputReport.LS
        if (shoulders and 0x80 != 0) buttons = buttons or InputReport.RS
        if (system and 0x01 != 0) buttons = buttons or InputReport.NEXUS
        val lt = triggerAxis(report[5].toInt() and 0xff, shoulders and 0x04 != 0)
        val rt = triggerAxis(report[6].toInt() and 0xff, shoulders and 0x08 != 0)
        return Sample(
            buttons = buttons,
            lx = stickByte(report[1].toInt() and 0xff, invert = false),
            ly = stickByte(report[2].toInt() and 0xff, invert = true),
            rx = stickByte(report[3].toInt() and 0xff, invert = false),
            ry = stickByte(report[4].toInt() and 0xff, invert = true),
            lt = lt,
            rt = rt,
        )
    }

    fun triggerEffect(percent: Int): ByteArray {
        val effect = ByteArray(11)
        val level = percent.coerceIn(0, 100)
        if (level == 0) {
            effect[0] = EFFECT_OFF.toByte()
            return effect
        }
        val stored = ((level * 8 - 1) / 100).coerceIn(0, 7)
        effect[0] = EFFECT_VIBRATION.toByte()
        effect[1] = (ZONES and 0xff).toByte()
        effect[2] = ((ZONES shr 8) and 0xff).toByte()
        var packed = 0
        for (zone in 0 until 10) {
            packed = packed or (stored shl (3 * zone))
        }
        effect[3] = (packed and 0xff).toByte()
        effect[4] = ((packed shr 8) and 0xff).toByte()
        effect[5] = ((packed shr 16) and 0xff).toByte()
        effect[6] = ((packed shr 24) and 0xff).toByte()
        effect[9] = FREQUENCY_HZ.toByte()
        return effect
    }

    private fun directions(nibble: Int): Int = when (nibble) {
        0 -> InputReport.UP
        1 -> InputReport.UP or InputReport.RIGHT
        2 -> InputReport.RIGHT
        3 -> InputReport.DOWN or InputReport.RIGHT
        4 -> InputReport.DOWN
        5 -> InputReport.DOWN or InputReport.LEFT
        6 -> InputReport.LEFT
        7 -> InputReport.UP or InputReport.LEFT
        else -> 0
    }

    private fun stickByte(raw: Int, invert: Boolean): Int {
        val centered = raw - 128
        val signed = if (invert) -centered else centered
        if (kotlin.math.abs(signed) < 10) return 0
        return (signed * 32767 / 127).coerceIn(-32767, 32767)
    }

    private fun triggerAxis(raw: Int, digital: Boolean): Int {
        if (raw == 0 && digital) return 65535
        return raw * 65535 / 255
    }

    private fun percent(byte: Byte): Int = (byte.toInt() and 0xff).coerceIn(0, 100)

    private fun motor(percent: Int): Byte = (percent.coerceIn(0, 100) * 255 / 100).toByte()

    private fun u16(packet: ByteArray, offset: Int): Int {
        return (packet[offset].toInt() and 0xff) or ((packet[offset + 1].toInt() and 0xff) shl 8)
    }
}

fun interface VibrationSink {
    fun onPacket(bytes: ByteArray)
}
