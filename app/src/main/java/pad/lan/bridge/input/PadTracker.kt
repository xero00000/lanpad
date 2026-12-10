package pad.lan.bridge.input

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import pad.lan.bridge.protocol.DualSense
import pad.lan.bridge.protocol.InputReport
import pad.lan.bridge.stream.PadSnapshot
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class PadTracker(
    private val pads: AtomicReference<PadSnapshot>,
    private val usbSony: AtomicBoolean = AtomicBoolean(false),
) {
    private val lock = Any()
    private var keyButtons = 0
    private var hatButtons = 0
    private var digitalLt = false
    private var digitalRt = false
    private var lx = 0
    private var ly = 0
    private var rx = 0
    private var ry = 0
    private var analogLt = 0
    private var analogRt = 0
    private var name = ""
    private var present = false

    fun onKey(event: KeyEvent): Boolean {
        val device = event.device ?: return false
        if (!isGamepad(device)) return false
        if (usbSony.get() && DualSense.isPad(device.vendorId, device.productId)) return true
        val bit = bitFor(event.keyCode) ?: return false
        val down = event.action == KeyEvent.ACTION_DOWN
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return true
        if (event.repeatCount > 0) return true
        synchronized(lock) {
            name = device.name ?: "Controller"
            present = true
            if (bit == LT_DIGITAL) digitalLt = down
            else if (bit == RT_DIGITAL) digitalRt = down
            else if (down) keyButtons = keyButtons or bit else keyButtons = keyButtons and bit.inv()
            publish()
        }
        return true
    }

    fun onMotion(event: MotionEvent): Boolean {
        val device = event.device ?: return false
        if (!isGamepad(device)) return false
        if (usbSony.get() && DualSense.isPad(device.vendorId, device.productId)) return true
        if (event.action != MotionEvent.ACTION_MOVE && event.action != MotionEvent.ACTION_HOVER_MOVE) return false
        synchronized(lock) {
            name = device.name ?: "Controller"
            present = true
            lx = InputReport.stick(axis(event, MotionEvent.AXIS_X, MotionEvent.AXIS_X), upIsPositive = false)
            ly = InputReport.stick(axis(event, MotionEvent.AXIS_Y, MotionEvent.AXIS_Y), upIsPositive = true)
            rx = InputReport.stick(axis(event, MotionEvent.AXIS_Z, MotionEvent.AXIS_RX), upIsPositive = false)
            ry = InputReport.stick(axis(event, MotionEvent.AXIS_RZ, MotionEvent.AXIS_RY), upIsPositive = true)
            analogLt = InputReport.trigger(axis(event, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE))
            analogRt = InputReport.trigger(axis(event, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS))
            val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
            val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
            var hat = 0
            if (hatX < -0.5f) hat = hat or InputReport.LEFT
            if (hatX > 0.5f) hat = hat or InputReport.RIGHT
            if (hatY < -0.5f) hat = hat or InputReport.UP
            if (hatY > 0.5f) hat = hat or InputReport.DOWN
            hatButtons = hat
            publish()
        }
        return true
    }

    fun snapshot(): PadSnapshot = pads.get()

    private fun publish() {
        pads.set(
            PadSnapshot(
                name = name,
                present = present,
                buttons = keyButtons or hatButtons,
                lx = lx,
                ly = ly,
                rx = rx,
                ry = ry,
                lt = if (digitalLt) 65535 else analogLt,
                rt = if (digitalRt) 65535 else analogRt,
            ),
        )
    }

    private fun axis(event: MotionEvent, primary: Int, secondary: Int): Float {
        val device = event.device
        if (device?.getMotionRange(primary) != null) return event.getAxisValue(primary)
        if (primary != secondary && device?.getMotionRange(secondary) != null) return event.getAxisValue(secondary)
        return event.getAxisValue(primary)
    }

    companion object {
        private const val LT_DIGITAL = -1
        private const val RT_DIGITAL = -2

        fun isGamepad(device: InputDevice): Boolean {
            if (device.isVirtual) return false
            val sources = device.sources
            val pad = sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD
            val joy = sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
            return pad || joy
        }

        fun bitFor(keyCode: Int): Int? = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> InputReport.A
            KeyEvent.KEYCODE_BUTTON_B -> InputReport.B
            KeyEvent.KEYCODE_BUTTON_X -> InputReport.X
            KeyEvent.KEYCODE_BUTTON_Y -> InputReport.Y
            KeyEvent.KEYCODE_BUTTON_L1 -> InputReport.LB
            KeyEvent.KEYCODE_BUTTON_R1 -> InputReport.RB
            KeyEvent.KEYCODE_BUTTON_THUMBL -> InputReport.LS
            KeyEvent.KEYCODE_BUTTON_THUMBR -> InputReport.RS
            KeyEvent.KEYCODE_BUTTON_START -> InputReport.MENU
            KeyEvent.KEYCODE_BUTTON_SELECT -> InputReport.VIEW
            KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_HOME -> InputReport.NEXUS
            KeyEvent.KEYCODE_DPAD_UP -> InputReport.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> InputReport.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> InputReport.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> InputReport.RIGHT
            KeyEvent.KEYCODE_BUTTON_L2 -> LT_DIGITAL
            KeyEvent.KEYCODE_BUTTON_R2 -> RT_DIGITAL
            else -> null
        }

        fun heldLabel(buttons: Int): String {
            val names = listOf(
                InputReport.A to "A",
                InputReport.B to "B",
                InputReport.X to "X",
                InputReport.Y to "Y",
                InputReport.LB to "LB",
                InputReport.RB to "RB",
                InputReport.LS to "LS",
                InputReport.RS to "RS",
                InputReport.VIEW to "View",
                InputReport.MENU to "Menu",
                InputReport.NEXUS to "Guide",
                InputReport.UP to "Up",
                InputReport.DOWN to "Down",
                InputReport.LEFT to "Left",
                InputReport.RIGHT to "Right",
            )
            return names.filter { buttons and it.first != 0 }.joinToString(" ") { it.second }.ifEmpty { "Idle" }
        }
    }
}
