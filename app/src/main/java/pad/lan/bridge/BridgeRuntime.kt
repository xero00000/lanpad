package pad.lan.bridge

import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pad.lan.bridge.input.DualSenseLink
import pad.lan.bridge.input.PadTracker
import pad.lan.bridge.net.DeviceLogin
import pad.lan.bridge.net.PlaySession
import pad.lan.bridge.net.RemotePlay
import pad.lan.bridge.net.XboxAuth
import pad.lan.bridge.net.XboxConsole
import pad.lan.bridge.stream.BridgeEvents
import pad.lan.bridge.stream.InputBridge
import pad.lan.bridge.stream.PadSnapshot
import pad.lan.bridge.ui.BridgeService
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

sealed interface Screen {
    data class SignedOut(val busy: Boolean = false, val error: String? = null) : Screen
    data class Code(val code: String, val url: String, val error: String? = null) : Screen
    data class Consoles(
        val gamertag: String,
        val consoles: List<XboxConsole>,
        val busy: Boolean = false,
        val error: String? = null,
    ) : Screen
    data class Live(
        val consoleName: String,
        val status: String,
        val controller: String,
        val held: String,
        val sticks: String,
        val packets: Long,
        val videoBytes: Long,
        val audioBytes: Long,
    ) : Screen
}

class BridgeRuntime(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val http = XboxAuth.client()
    private val auth = XboxAuth(http)
    private val remote = RemotePlay(http, auth)
    private val pads = AtomicReference(PadSnapshot())
    private val usbSony = AtomicBoolean(false)
    val tracker = PadTracker(pads, usbSony)
    private var play: PlaySession? = null
    private var bridge: InputBridge? = null
    private var dualSense: DualSenseLink? = null
    private var job: Job? = null
    private val screenState = MutableStateFlow<Screen>(Screen.SignedOut())
    val screen: StateFlow<Screen> = screenState

    init {
        val saved = prefs().getString(KEY_REFRESH, null)
        if (!saved.isNullOrEmpty()) restore(saved)
    }

    fun signIn() {
        job?.cancel()
        screenState.value = Screen.SignedOut(busy = true)
        job = scope.launch {
            try {
                val login = ioRetry { auth.startDeviceLogin() }
                screenState.value = Screen.Code(login.userCode, login.verificationUrl)
                poll(login)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                screenState.value = Screen.SignedOut(error = explain(error))
            }
        }
    }

    fun refreshConsoles() {
        val current = play ?: return
        scope.launch {
            val shown = screenState.value as? Screen.Consoles ?: return@launch
            screenState.value = shown.copy(busy = true, error = null)
            try {
                val list = ioRetry { remote.consoles(current) }
                screenState.value = shown.copy(consoles = list, busy = false)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (error is RemotePlay.SignedOut) {
                    signOut()
                } else {
                    screenState.value = shown.copy(busy = false, error = error.message)
                }
            }
        }
    }

    fun connect(console: XboxConsole) {
        val current = play ?: return
        job?.cancel()
        releaseTriggers(dualSense)
        screenState.value = Screen.Live(
            consoleName = console.name,
            status = "Waking the Xbox",
            controller = "No controller yet",
            held = "Idle",
            sticks = "Sticks centered",
            packets = 0,
            videoBytes = 0,
            audioBytes = 0,
        )
        app.startForegroundService(Intent(app, BridgeService::class.java))
        val triggers = DualSenseLink(app, pads, usbSony) { notePad() }
        dualSense = triggers
        triggers.start()
        job = scope.launch {
            try {
                val home = withContext(Dispatchers.IO) {
                    try {
                        remote.wake(current, console.id)
                    } catch (_: Exception) {
                    }
                    updateLive { it.copy(status = "Starting remote play") }
                    remote.start(current, console.id)
                }
                val link = InputBridge(app, events(console.name), pads, triggers)
                bridge = link
                link.start(home)
            } catch (error: Exception) {
                if (error is CancellationException) {
                    releaseTriggers(triggers)
                    throw error
                }
                bridge?.stop()
                bridge = null
                releaseTriggers(triggers)
                app.stopService(Intent(app, BridgeService::class.java))
                if (error is RemotePlay.SignedOut) {
                    signOut()
                } else {
                    val session = play
                    if (session != null) {
                        screenState.value = Screen.Consoles(
                            gamertag = session.gamertag.ifEmpty { "Xbox" },
                            consoles = emptyList(),
                            error = error.message ?: "Could not connect",
                        )
                        refreshConsoles()
                    } else {
                        screenState.value = Screen.SignedOut(error = error.message)
                    }
                }
            }
        }
    }

    fun rescanPads() {
        dualSense?.rescan()
    }

    fun disconnect() {
        stopBridge()
        val session = play
        if (session == null) {
            screenState.value = Screen.SignedOut()
        } else {
            screenState.value = Screen.Consoles(session.gamertag.ifEmpty { "Xbox" }, emptyList(), busy = true)
            refreshConsoles()
        }
    }

    fun signOut() {
        stopBridge()
        play = null
        prefs().edit().remove(KEY_REFRESH).apply()
        screenState.value = Screen.SignedOut()
    }

    private fun stopBridge() {
        job?.cancel()
        bridge?.stop()
        bridge = null
        releaseTriggers(dualSense)
        app.stopService(Intent(app, BridgeService::class.java))
    }

    fun onKey(event: KeyEvent): Boolean {
        val handled = tracker.onKey(event)
        if (handled) notePad()
        return handled && screenState.value is Screen.Live
    }

    fun onMotion(event: MotionEvent): Boolean {
        val handled = tracker.onMotion(event)
        if (handled) notePad()
        return handled && screenState.value is Screen.Live
    }

    private fun notePad() {
        val pad = tracker.snapshot()
        val live = screenState.value as? Screen.Live ?: return
        screenState.value = live.copy(
            controller = if (pad.present) pad.name.ifEmpty { "Controller" } else "No controller yet",
            held = PadTracker.heldLabel(InputReportBits(pad.buttons)),
            sticks = sticks(pad),
        )
        bridge?.poke()
    }

    private fun restore(refresh: String) {
        screenState.value = Screen.SignedOut(busy = true)
        scope.launch {
            try {
                val session = ioRetry { auth.session(refresh) }
                remember(session)
                val list = ioRetry { remote.consoles(session) }
                screenState.value = Screen.Consoles(session.gamertag.ifEmpty { "Xbox" }, list)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                screenState.value = Screen.SignedOut(error = explain(error))
            }
        }
    }

    private suspend fun poll(login: DeviceLogin) {
        while (System.currentTimeMillis() < login.expiresAtMs) {
            val refresh = try {
                withContext(Dispatchers.IO) { auth.pollDeviceLogin(login) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                noteCodeError(login, explain(error))
                delay(login.intervalSeconds * 1000L)
                continue
            }
            if (refresh != null) {
                finishSignIn(login, refresh)
                return
            }
            delay(login.intervalSeconds * 1000L)
        }
        screenState.value = Screen.SignedOut(error = "That sign-in code expired")
    }

    private suspend fun finishSignIn(login: DeviceLogin, refresh: String) {
        while (System.currentTimeMillis() < login.expiresAtMs) {
            try {
                val session = withContext(Dispatchers.IO) { auth.session(refresh) }
                remember(session)
                val list = withContext(Dispatchers.IO) { remote.consoles(session) }
                screenState.value = Screen.Consoles(session.gamertag.ifEmpty { "Xbox" }, list)
                return
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                noteCodeError(login, explain(error))
                delay(2_000)
            }
        }
        prefs().edit().putString(KEY_REFRESH, refresh).apply()
        screenState.value = Screen.SignedOut(error = "Microsoft accepted the sign-in. Open Lan Pad again to load the consoles.")
    }

    private fun noteCodeError(login: DeviceLogin, message: String) {
        val shown = screenState.value as? Screen.Code
        screenState.value = (shown ?: Screen.Code(login.userCode, login.verificationUrl)).copy(error = message)
    }

    private suspend fun <T> ioRetry(times: Int = 3, block: () -> T): T {
        var last: Exception? = null
        repeat(times) { attempt ->
            try {
                return withContext(Dispatchers.IO) { block() }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                last = error
                if (attempt != times - 1) delay(800)
            }
        }
        throw last ?: IOException("Sign-in failed")
    }

    private fun explain(error: Exception): String {
        val message = error.message.orEmpty()
        if (message.contains("No address associated", ignoreCase = true) ||
            message.contains("Unable to resolve host", ignoreCase = true)
        ) {
            return "The phone could not look up Microsoft. Check Wi-Fi, then try again."
        }
        return message.ifBlank { "Sign-in failed" }
    }

    private fun releaseTriggers(link: DualSenseLink?) {
        link?.stop()
        if (link == null || dualSense === link) dualSense = null
    }

    private fun remember(session: PlaySession) {
        play = session
        prefs().edit().putString(KEY_REFRESH, session.refreshToken).apply()
    }

    private fun events(consoleName: String) = object : BridgeEvents {
        override fun status(text: String) {
            scope.launch { updateLive { it.copy(status = text) } }
        }
        override fun opened() {
            scope.launch { updateLive { it.copy(status = "Forwarding the controller") } }
        }
        override fun closed(message: String?) {
            scope.launch {
                bridge = null
                releaseTriggers(dualSense)
                app.stopService(Intent(app, BridgeService::class.java))
                val session = play
                if (session == null) {
                    screenState.value = Screen.SignedOut(error = message)
                } else if (screenState.value is Screen.Live) {
                    screenState.value = Screen.Consoles(
                        gamertag = session.gamertag.ifEmpty { "Xbox" },
                        consoles = emptyList(),
                        error = message,
                    )
                    refreshConsoles()
                }
            }
        }
        override fun stats(inputPackets: Long, videoBytes: Long, audioBytes: Long) {
            scope.launch {
                updateLive { it.copy(packets = inputPackets, videoBytes = videoBytes, audioBytes = audioBytes, consoleName = consoleName) }
            }
        }
    }

    private fun updateLive(block: (Screen.Live) -> Screen.Live) {
        val live = screenState.value as? Screen.Live ?: return
        screenState.value = block(live)
    }

    private fun prefs() = EncryptedSharedPreferences.create(
        app,
        "lanpad",
        MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    companion object {
        private const val KEY_REFRESH = "refresh"

        fun from(context: Context): BridgeRuntime = (context.applicationContext as LanPadApp).bridge

        fun sticks(pad: PadSnapshot): String {
            fun axis(value: Int) = "%+.2f".format(value / 32767f)
            return "LX ${axis(pad.lx)}  LY ${axis(pad.ly)}  RX ${axis(pad.rx)}  RY ${axis(pad.ry)}"
        }
    }
}

private fun InputReportBits(buttons: Int): Int = pad.lan.bridge.protocol.InputReport.withGuideChord(buttons)
