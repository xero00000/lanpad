package pad.lan.bridge.stream

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.NetworkMonitor
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import pad.lan.bridge.net.HomeSession
import pad.lan.bridge.protocol.InputReport
import pad.lan.bridge.protocol.VibrationSink
import pad.lan.bridge.protocol.consoleOffer
import pad.lan.bridge.protocol.extraLanCandidates
import pad.lan.bridge.protocol.hasLanHost
import pad.lan.bridge.protocol.iceUfrag
import pad.lan.bridge.protocol.normalizeCandidate
import pad.lan.bridge.protocol.preferLanHosts
import pad.lan.bridge.protocol.rewriteHostLine
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class PadSnapshot(
    val name: String = "",
    val present: Boolean = false,
    val buttons: Int = 0,
    val lx: Int = 0,
    val ly: Int = 0,
    val rx: Int = 0,
    val ry: Int = 0,
    val lt: Int = 0,
    val rt: Int = 0,
)

interface BridgeEvents {
    fun status(text: String)
    fun opened()
    fun closed(message: String?)
    fun stats(inputPackets: Long, videoBytes: Long, audioBytes: Long)
}

/**
 * Remote-play session that forwards a controller. The console will only take
 * an offer with Opus and H.264, so those sections stay in the offer. The phone
 * does not decode or play them; the TV keeps the picture and the sound.
 */
class InputBridge(
    context: Context,
    private val events: BridgeEvents,
    private val pads: AtomicReference<PadSnapshot>,
    private val triggers: VibrationSink = VibrationSink { },
) {
    private val appContext = context.applicationContext
    private val thread = HandlerThread("lanpad-rtc").also { it.start() }
    private val handler = Handler(thread.looper)
    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private var session: HomeSession? = null
    private var peer: PeerConnection? = null
    private var factory: PeerConnectionFactory? = null
    private var input: DataChannel? = null
    private var control: DataChannel? = null
    private var message: DataChannel? = null
    private val startedAt = System.nanoTime()
    private val inputOn = AtomicBoolean(false)
    private val padOn = AtomicBoolean(false)
    private val openedOnce = AtomicBoolean(false)
    private var sequence = 0L
    private var inputPackets = 0L
    private val sendLock = Any()

    fun start(home: HomeSession) {
        running.set(true)
        session = home
        handler.post {
            try {
                connect(home)
            } catch (error: Exception) {
                if (running.getAndSet(false)) events.closed(error.message ?: "The bridge stopped")
                shutdown()
            }
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        handler.post { shutdown() }
    }

    private fun connect(home: HomeSession) {
        events.status("Negotiating with the Xbox")
        if (factoryReady.compareAndSet(false, true)) {
            // The bundled monitor registers a receiver without the Android 14 flag and
            // aborts the process. LanNetworks lists the Wi-Fi address without that receiver.
            NetworkMonitor.init(appContext)
            NetworkMonitor.getInstance().setNetworkChangeDetectorFactory { _, context ->
                LanNetworks(context)
            }
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appContext)
                    .setFieldTrials("WebRTC-HideLocalIpsWithMdns/Disabled/")
                    .createInitializationOptions(),
            )
        }
        val video = XboxVideo()
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(video)
            .setVideoDecoderFactory(video)
            .createPeerConnectionFactory()
        val localIce = java.util.Collections.synchronizedList(ArrayList<String>())
        val gathered = CountDownLatch(1)
        val iceUp = AtomicBoolean(false)
        val pc = factory!!.createPeerConnection(
            PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
                disableIPv6OnWifi = true
                networkPreference = PeerConnection.AdapterType.WIFI
            },
            object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED,
                        -> {
                            iceUp.set(true)
                            if (!openedOnce.get()) events.status("Opening the controller channel")
                        }
                        PeerConnection.IceConnectionState.FAILED ->
                            fail("The phone could not reach the Xbox. Use the same Wi-Fi as the console.")
                        else -> {}
                    }
                }
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                    if (state == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown()
                }
                override fun onIceCandidate(candidate: IceCandidate) {
                    localIce.add(candidateJson(candidate))
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
                override fun onAddStream(stream: org.webrtc.MediaStream) {}
                override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
                override fun onDataChannel(channel: DataChannel) {}
                override fun onRenegotiationNeeded() {}
                override fun onAddTrack(receiver: org.webrtc.RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {
                    receiver.track()?.setEnabled(false)
                }
            },
        ) ?: throw IllegalStateException("Could not open a connection to the Xbox")
        peer = pc
        channel(pc, "chat", "chatV1")
        control = channel(pc, "control", "controlV1")
        input = channel(pc, "input", "1.0")
        watchInput(input)
        message = channel(pc, "message", "messageV1")
        pc.addTransceiver(
            org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV),
        )
        pc.addTransceiver(
            org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY),
        )
        message?.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (message?.state() == DataChannel.State.OPEN) sendHandshake()
            }
            override fun onMessage(buffer: DataChannel.Buffer) = onControlMessage(buffer)
        })
        val offer = consoleOffer(awaitOffer(pc).description)
        awaitSetLocal(pc, SessionDescription(SessionDescription.Type.OFFER, offer))
        gathered.await(12, TimeUnit.SECONDS)
        val ipv4 = LanNetworks.ipv4(appContext)
        val gatheredSdp = preferLanHosts(consoleOffer(pc.localDescription?.description ?: offer), ipv4)
        if (!hasLanHost(gatheredSdp)) {
            throw IllegalStateException("The phone did not get a Wi-Fi address. Join the same Wi-Fi as the Xbox, then try again.")
        }
        events.status("Waiting for the Xbox")
        val answer = home.offer(gatheredSdp)
        awaitSetRemote(pc, SessionDescription(SessionDescription.Type.ANSWER, answer))
        val ufrag = iceUfrag(gatheredSdp)
        val ours = synchronized(localIce) { localIce.toList() }.map { postedCandidate(it, ipv4, ufrag) }
        val remote = home.candidates(ours)
        for (row in remoteRows(remote)) addRemoteCandidate(pc, row)
        if (!iceUp.get()) events.status("Reaching the Xbox on the network")
        handler.postDelayed({
            if (!running.get() || openedOnce.get()) return@postDelayed
            events.status(
                if (iceUp.get()) "The Xbox has not opened the controller channel"
                else "Still reaching the Xbox. Keep the phone on the same Wi-Fi.",
            )
        }, 15_000)
        val nudge = object : Runnable {
            override fun run() {
                if (!running.get() || openedOnce.get()) return
                if (message?.state() == DataChannel.State.OPEN) beginInput(fallback = true)
                else handler.postDelayed(this, 500)
            }
        }
        handler.postDelayed(nudge, 3_000)
        val ticker = Thread {
            val addBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
            while (running.get()) {
                try {
                    if (inputOn.get() && !padOn.get() && System.nanoTime() > addBy) addPad()
                    if (inputOn.get() && padOn.get()) sendReport()
                    Thread.sleep(16)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        ticker.name = "lanpad-input"
        ticker.start()
        Thread {
            while (running.get()) {
                try {
                    home.keepalive()
                    publishStats(pc)
                    Thread.sleep(2_000)
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                    try {
                        Thread.sleep(2_000)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }.apply { name = "lanpad-keepalive"; isDaemon = true; start() }
    }

    private fun publishStats(pc: PeerConnection) {
        val latch = CountDownLatch(1)
        var video = 0L
        var audio = 0L
        pc.getStats { report ->
            for (stat in report.statsMap.values) {
                if (stat.type != "inbound-rtp") continue
                val kind = stat.members["kind"]?.toString()
                val bytes = (stat.members["bytesReceived"] as? Number)?.toLong() ?: 0L
                if (kind == "video") video += bytes
                if (kind == "audio") audio += bytes
            }
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        events.stats(inputPackets, video, audio)
    }

    private fun sendHandshake() {
        send(message, JSONObject().put("type", "Handshake").put("version", "messageV1").put("id", newId()).put("cv", "0"))
    }

    private fun watchInput(channel: DataChannel?) {
        channel?.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {}
            override fun onMessage(buffer: DataChannel.Buffer) {
                val data = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                try {
                    triggers.onPacket(bytes)
                } catch (_: Exception) {
                }
            }
        })
    }

    private fun onControlMessage(buffer: DataChannel.Buffer) {
        val bytes = ByteArray(buffer.data.remaining())
        buffer.data.get(bytes)
        val text = bytes.toString(Charsets.UTF_8)
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return
        }
        when (json.optString("type")) {
            "HandshakeAck" -> beginInput(fallback = false)
            "TransactionStart", "Message" -> {
                val target = json.optString("target")
                    if (target == "/streaming/sessionLifetimeManagement/serverInitiatedDisconnect") {
                    complete(json.optString("id"), "")
                    fail("The Xbox ended remote play")
                } else if (target == "/streaming/systemUi/messages/ShowMessageDialog") {
                    complete(json.optString("id"), JSONObject().put("Result", 0))
                }
            }
        }
    }

    private fun beginInput(fallback: Boolean) {
        if (!openedOnce.compareAndSet(false, true)) return
        send(
            control,
            JSONObject()
                .put("message", "authorizationRequest")
                .put("accessKey", "4BDB3609-C1F1-4195-9B37-FEFF45DA8B8E"),
        )
        send(control, JSONObject().put("message", "gamepadChanged").put("gamepadIndex", 0).put("wasAdded", true))
        send(control, JSONObject().put("message", "gamepadChanged").put("gamepadIndex", 0).put("wasAdded", false))
        sendBytes(input, InputReport.clientMetadata(elapsedMs()))
        for ((target, content) in configurationMessages()) {
            send(
                message,
                JSONObject()
                    .put("type", "Message")
                    .put("content", content.toString())
                    .put("id", newId())
                    .put("target", target)
                    .put("cv", ""),
            )
        }
        inputOn.set(true)
        events.opened()
        if (fallback) events.status("Controller channel is up")
    }

    private fun configurationMessages(): List<Pair<String, JSONObject>> = listOf(
        "/streaming/systemUi/configuration" to JSONObject().put("version", JSONArray().put(0).put(2).put(0)).put("systemUis", JSONArray()),
        "/streaming/properties/clientappinstallidchanged" to JSONObject().put("clientAppInstallId", newId()),
        "/streaming/characteristics/orientationchanged" to JSONObject().put("orientation", 0),
        "/streaming/characteristics/touchinputenabledchanged" to JSONObject().put("touchInputEnabled", false),
        "/streaming/characteristics/clientdevicecapabilities" to JSONObject(),
        "/streaming/characteristics/dimensionschanged" to JSONObject()
            .put("horizontal", 1920)
            .put("vertical", 1080)
            .put("preferredWidth", 1920)
            .put("preferredHeight", 1080)
            .put("safeAreaLeft", 0)
            .put("safeAreaTop", 0)
            .put("safeAreaRight", 1920)
            .put("safeAreaBottom", 1080)
            .put("supportsCustomResolution", true),
    )

    private fun addPad() {
        if (!padOn.compareAndSet(false, true)) return
        send(control, JSONObject().put("message", "gamepadChanged").put("gamepadIndex", 0).put("wasAdded", true))
    }

    fun poke() {
        if (inputOn.get() && padOn.compareAndSet(false, true)) {
            handler.post {
                send(control, JSONObject().put("message", "gamepadChanged").put("gamepadIndex", 0).put("wasAdded", true))
                sendReport()
            }
        } else if (inputOn.get()) {
            handler.post { sendReport() }
        }
    }

    private fun sendReport() {
        val pad = pads.get() ?: return
        if (!pad.present && !padOn.get()) return
        if (pad.present) addPad()
        val frame = InputReport.gamepadFrame(pad.buttons, pad.lx, pad.ly, pad.rx, pad.ry, pad.lt, pad.rt)
        synchronized(sendLock) {
            sequence += 1
            writeBytes(input, InputReport.report(sequence, elapsedMs(), frame))
            inputPackets += 1
        }
    }

    private fun complete(id: String, content: Any) {
        send(
            message,
            JSONObject()
                .put("type", "TransactionComplete")
                .put("content", content.toString())
                .put("id", id)
                .put("cv", ""),
        )
    }

    private fun elapsedMs(): Double = (System.nanoTime() - startedAt) / 1_000_000.0

    private fun fail(message: String) {
        if (!running.getAndSet(false)) return
        events.closed(message)
        handler.post { shutdown() }
    }

    private fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        inputOn.set(false)
        try {
            peer?.close()
        } catch (_: Exception) {
        }
        try {
            peer?.dispose()
        } catch (_: Exception) {
        }
        peer = null
        try {
            factory?.dispose()
        } catch (_: Exception) {
        }
        factory = null
        try {
            session?.stop()
        } catch (_: Exception) {
        }
        session = null
        thread.quitSafely()
    }

    private fun channel(pc: PeerConnection, label: String, protocol: String): DataChannel {
        val init = DataChannel.Init().apply {
            ordered = true
            this.protocol = protocol
        }
        return pc.createDataChannel(label, init)
    }

    private fun send(channel: DataChannel?, json: JSONObject) {
        sendBytes(channel, json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendBytes(channel: DataChannel?, bytes: ByteArray) {
        synchronized(sendLock) { writeBytes(channel, bytes) }
    }

    private fun writeBytes(channel: DataChannel?, bytes: ByteArray) {
        if (channel?.state() != DataChannel.State.OPEN) return
        channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))
    }

    private fun candidateJson(candidate: IceCandidate): String = JSONObject()
        .put("candidate", candidate.sdp)
        .put("sdpMid", candidate.sdpMid ?: "0")
        .put("sdpMLineIndex", candidate.sdpMLineIndex)
        .toString()

    private fun postedCandidate(json: String, ipv4: String, ufrag: String): String {
        val obj = JSONObject(json)
        obj.put("candidate", rewriteHostLine(obj.optString("candidate"), ipv4))
        if (ufrag.isNotEmpty()) obj.put("usernameFragment", ufrag)
        return obj.toString()
    }

    private fun remoteRows(remote: JSONArray): List<JSONObject> {
        val rows = ArrayList<JSONObject>()
        for (i in 0 until remote.length()) {
            when (val item = remote.opt(i)) {
                is JSONObject -> rows.add(item)
                is String -> {
                    val text = item.trim()
                    if (text.startsWith("{")) {
                        try {
                            rows.add(JSONObject(text))
                        } catch (_: Exception) {
                        }
                    } else if (text.contains("candidate:")) {
                        rows.add(JSONObject().put("candidate", text).put("sdpMid", "0").put("sdpMLineIndex", 0))
                    }
                }
            }
        }
        return rows
    }

    private fun addRemoteCandidate(pc: PeerConnection, row: JSONObject) {
        val raw = row.optString("candidate")
        val line = normalizeCandidate(raw) ?: return
        val mid = row.optString("sdpMid", "0")
        val index = when (val value = row.opt("sdpMLineIndex")) {
            is Number -> value.toInt()
            is String -> value.toIntOrNull() ?: 0
            else -> 0
        }
        val lines = (extraLanCandidates(line) + line).mapNotNull { normalizeCandidate(it) }
        for (item in lines) {
            pc.addIceCandidate(IceCandidate(mid, index, item))
        }
    }

    private fun awaitOffer(pc: PeerConnection): SessionDescription {
        val latch = CountDownLatch(1)
        val box = arrayOfNulls<SessionDescription>(1)
        val error = arrayOfNulls<String>(1)
        pc.createOffer(object : SimpleSdp() {
            override fun onCreateSuccess(description: SessionDescription) {
                box[0] = description
                latch.countDown()
            }
            override fun onCreateFailure(message: String?) {
                error[0] = message
                latch.countDown()
            }
        }, MediaConstraints())
        if (!latch.await(10, TimeUnit.SECONDS) || box[0] == null) {
            throw IllegalStateException(error[0] ?: "Could not build the remote-play offer")
        }
        return box[0]!!
    }

    private fun awaitSetLocal(pc: PeerConnection, description: SessionDescription) {
        awaitSet(description, "local") { observer -> pc.setLocalDescription(observer, description) }
    }

    private fun awaitSetRemote(pc: PeerConnection, description: SessionDescription) {
        awaitSet(description, "remote") { observer -> pc.setRemoteDescription(observer, description) }
    }

    private fun awaitSet(description: SessionDescription, side: String, call: (SdpObserver) -> Unit) {
        val latch = CountDownLatch(1)
        val error = arrayOfNulls<String>(1)
        call(object : SimpleSdp() {
            override fun onSetSuccess() = latch.countDown()
            override fun onSetFailure(message: String?) {
                error[0] = message
                latch.countDown()
            }
        })
        if (!latch.await(10, TimeUnit.SECONDS) || error[0] != null) {
            throw IllegalStateException(error[0] ?: "The Xbox $side description was rejected")
        }
    }

    private open class SimpleSdp : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(message: String?) {}
        override fun onSetFailure(message: String?) {}
    }

    private fun newId(): String = UUID.randomUUID().toString()

    companion object {
        private val factoryReady = AtomicBoolean(false)
    }
}
