package pad.lan.bridge.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Controller reports for the current xbox.com remote-play input channel.
 * Sticks are full-scale and up is positive. Triggers are 0..65535.
 */
object InputReport {
    const val NEXUS = 1 shl 1
    const val MENU = 1 shl 2
    const val VIEW = 1 shl 3
    const val A = 1 shl 4
    const val B = 1 shl 5
    const val X = 1 shl 6
    const val Y = 1 shl 7
    const val UP = 1 shl 8
    const val DOWN = 1 shl 9
    const val LEFT = 1 shl 10
    const val RIGHT = 1 shl 11
    const val LB = 1 shl 12
    const val RB = 1 shl 13
    const val LS = 1 shl 14
    const val RS = 1 shl 15

    private const val KIND_GAMEPAD = 2
    private const val KIND_CLIENT_METADATA = 8

    fun stick(androidAxis: Float, upIsPositive: Boolean): Int {
        val raw = if (upIsPositive) -androidAxis else androidAxis
        val shaped = if (kotlin.math.abs(raw) < 0.08f) 0f else raw
        return (shaped * 32767f).roundToInt().coerceIn(-32767, 32767)
    }

    fun trigger(axis: Float): Int = (axis.coerceIn(0f, 1f) * 65535f).roundToInt()

    fun withGuideChord(buttons: Int): Int {
        if (buttons and VIEW != 0 && buttons and MENU != 0) {
            return buttons and VIEW.inv() and MENU.inv() or NEXUS
        }
        return buttons
    }

    fun gamepadFrame(buttons: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int): ByteArray {
        val out = ByteBuffer.allocate(23).order(ByteOrder.LITTLE_ENDIAN)
        out.put(0)
        out.putShort(withGuideChord(buttons).toShort())
        out.putShort(lx.toShort())
        out.putShort(ly.toShort())
        out.putShort(rx.toShort())
        out.putShort(ry.toShort())
        out.putShort(lt.coerceIn(0, 65535).toShort())
        out.putShort(rt.coerceIn(0, 65535).toShort())
        out.putInt(1)
        out.order(ByteOrder.BIG_ENDIAN)
        out.putInt(1)
        return out.array()
    }

    fun report(sequence: Long, elapsedMs: Double, frame: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(14 + 1 + frame.size).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(KIND_GAMEPAD.toShort())
        out.putInt(sequence.toInt())
        out.putLong(java.lang.Double.doubleToRawLongBits(elapsedMs))
        out.put(1)
        out.put(frame)
        return out.array()
    }

    fun clientMetadata(elapsedMs: Double): ByteArray {
        val out = ByteBuffer.allocate(15).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(KIND_CLIENT_METADATA.toShort())
        out.position(6)
        out.putLong(java.lang.Double.doubleToRawLongBits(elapsedMs))
        out.put(1)
        return out.array()
    }
}
