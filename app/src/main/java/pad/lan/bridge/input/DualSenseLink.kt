package pad.lan.bridge.input

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import pad.lan.bridge.protocol.DualSense
import pad.lan.bridge.protocol.VibrationSink
import pad.lan.bridge.stream.PadSnapshot
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns a DualSense HID interface over USB and applies Xbox trigger rumble.
 * Claiming the interface detaches Android's driver, so this link also reads
 * the input report and publishes the pad. Bluetooth pads stay on PadTracker.
 */
class DualSenseLink(
    context: Context,
    private val pads: AtomicReference<PadSnapshot>,
    private val active: AtomicBoolean,
    private val onPad: () -> Unit,
) : VibrationSink {
    private val appContext = context.applicationContext
    private val started = AtomicBoolean(false)
    private val generation = AtomicInteger(0)
    private val session = AtomicInteger(0)
    private val pending = AtomicReference<ByteArray?>(null)
    private val asked = HashSet<Int>()
    private val sessionLock = Any()
    private val timerThread = HandlerThread("lanpad-dualsense-timer")
    private var timer: Handler? = null
    private var connection: UsbDeviceConnection? = null
    private var iface: UsbInterface? = null
    private var inEndpoint: UsbEndpoint? = null
    private var outEndpoint: UsbEndpoint? = null
    private var interfaceId = 0
    private var openId = -1
    private var label = "DualSense"
    private var reader: Thread? = null
    private var lastButtons = 0
    private var lastUi = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = deviceExtra(intent) ?: return
                    if (device.deviceId == openId) release()
                }
                ACTION_USB_PERMISSION -> {
                    val device = deviceExtra(intent) ?: return
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) open(device)
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> scan()
            }
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        timerThread.start()
        timer = Handler(timerThread.looper)
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }
        scan()
    }

    fun rescan() {
        if (started.get()) scan()
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        generation.incrementAndGet()
        pending.set(null)
        timer?.removeCallbacksAndMessages(null)
        timerThread.quitSafely()
        val thread = synchronized(sessionLock) {
            val current = reader
            closeLocked()
            current
        }
        thread?.join(300)
        try {
            appContext.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        asked.clear()
    }

    override fun onPacket(bytes: ByteArray) {
        if (!started.get()) return
        val vibe = DualSense.vibration(bytes) ?: return
        val gen = generation.incrementAndGet()
        val wait = vibe.delayMs.toLong().coerceIn(0, 2_000)
        timer?.postDelayed({
            if (gen != generation.get() || !started.get()) return@postDelayed
            pending.set(DualSense.usbOutput(vibe))
            if (vibe.durationMs <= 0) return@postDelayed
            val pulses = if (vibe.repeat == 0) 1 else vibe.repeat.coerceAtMost(20) + 1
            val hold = vibe.durationMs.toLong() * pulses
            timer?.postDelayed({
                if (gen == generation.get()) pending.set(DualSense.usbOutput(DualSense.Vibration()))
            }, hold.coerceIn(0, 8_000))
        }, wait)
    }

    private fun scan() {
        val manager = usb() ?: return
        for (device in manager.deviceList.values) {
            if (!DualSense.isPad(device.vendorId, device.productId)) continue
            if (manager.hasPermission(device)) open(device) else ask(device, manager)
        }
    }

    private fun ask(device: UsbDevice, manager: UsbManager) {
        if (!asked.add(device.deviceId)) return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName),
            flags,
        )
        manager.requestPermission(device, pendingIntent)
    }

    private fun open(device: UsbDevice) {
        if (!DualSense.isPad(device.vendorId, device.productId)) return
        val manager = usb() ?: return
        if (!manager.hasPermission(device)) return
        val previous = synchronized(sessionLock) {
            if (openId == device.deviceId && reader?.isAlive == true) return
            val current = reader
            closeLocked()
            val opened = manager.openDevice(device)
            val hid = opened?.let { hid(device) }
            if (opened == null || hid == null || !opened.claimInterface(hid.intf, true)) {
                opened?.close()
                return
            }
            connection = opened
            iface = hid.intf
            inEndpoint = hid.input
            outEndpoint = hid.output
            interfaceId = hid.intf.id
            openId = device.deviceId
            label = if (device.productId == DualSense.PRODUCT_EDGE) "DualSense Edge" else "DualSense"
            active.set(true)
            writeLocked(DualSense.usbOutput(DualSense.Vibration()))
            val ticket = session.incrementAndGet()
            reader = Thread({ readLoop(ticket) }, "lanpad-dualsense").also { it.start() }
            current
        }
        previous?.join(300)
        pads.set(PadSnapshot(name = label, present = true))
        onPad()
    }

    private fun release() {
        val thread = synchronized(sessionLock) {
            val current = reader
            closeLocked()
            current
        }
        thread?.join(300)
        if (pads.get().name == label) {
            pads.set(PadSnapshot())
            onPad()
        }
    }

    private fun closeLocked() {
        session.incrementAndGet()
        val conn = connection
        val intf = iface
        if (conn != null && intf != null) {
            try {
                writeLocked(DualSense.usbOutput(DualSense.Vibration()))
            } catch (_: Exception) {
            }
            try {
                conn.releaseInterface(intf)
            } catch (_: Exception) {
            }
            try {
                conn.close()
            } catch (_: Exception) {
            }
        }
        connection = null
        iface = null
        inEndpoint = null
        outEndpoint = null
        openId = -1
        active.set(false)
        reader = null
    }

    private fun readLoop(ticket: Int) {
        val buffer = ByteArray(64)
        while (session.get() == ticket) {
            val conn: UsbDeviceConnection
            val endpoint: UsbEndpoint
            synchronized(sessionLock) {
                val current = connection
                val input = inEndpoint
                if (session.get() != ticket || current == null || input == null) return
                conn = current
                endpoint = input
            }
            val output = pending.getAndSet(null)
            if (output != null && session.get() == ticket) {
                synchronized(sessionLock) {
                    if (session.get() == ticket) writeLocked(output)
                }
            }
            val count = try {
                conn.bulkTransfer(endpoint, buffer, buffer.size, 50)
            } catch (_: Exception) {
                -1
            }
            if (session.get() != ticket) return
            if (count < 0) {
                try {
                    Thread.sleep(20)
                } catch (_: InterruptedException) {
                    return
                }
                continue
            }
            if (count < 11) continue
            val sample = DualSense.sample(buffer, count) ?: continue
            if (session.get() == ticket) publish(sample)
        }
    }

    private fun publish(sample: DualSense.Sample) {
        pads.set(
            PadSnapshot(
                name = label,
                present = true,
                buttons = sample.buttons,
                lx = sample.lx,
                ly = sample.ly,
                rx = sample.rx,
                ry = sample.ry,
                lt = sample.lt,
                rt = sample.rt,
            ),
        )
        val now = SystemClock.uptimeMillis()
        if (sample.buttons != lastButtons || now - lastUi >= 100) {
            lastButtons = sample.buttons
            lastUi = now
            onPad()
        }
    }

    private fun writeLocked(report: ByteArray) {
        val conn = connection ?: return
        val endpoint = outEndpoint
        if (endpoint != null) {
            conn.bulkTransfer(endpoint, report, report.size, 20)
        } else {
            conn.controlTransfer(
                0x21,
                0x09,
                0x0200 or DualSense.USB_OUTPUT_ID,
                interfaceId,
                report,
                report.size,
                20,
            )
        }
    }

    private fun hid(device: UsbDevice): Hid? {
        for (index in 0 until device.interfaceCount) {
            val intf = device.getInterface(index)
            if (intf.interfaceClass != UsbConstants.USB_CLASS_HID) continue
            var input: UsbEndpoint? = null
            var output: UsbEndpoint? = null
            for (endpointIndex in 0 until intf.endpointCount) {
                val endpoint = intf.getEndpoint(endpointIndex)
                if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_INT) continue
                if (endpoint.direction == UsbConstants.USB_DIR_IN) input = endpoint else output = endpoint
            }
            if (input != null) return Hid(intf, input, output)
        }
        return null
    }

    private fun usb(): UsbManager? = appContext.getSystemService(UsbManager::class.java)

    private fun deviceExtra(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    private class Hid(
        val intf: UsbInterface,
        val input: UsbEndpoint,
        val output: UsbEndpoint?,
    )

    companion object {
        private const val ACTION_USB_PERMISSION = "pad.lan.bridge.USB_PERMISSION"
    }
}
