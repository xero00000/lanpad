package pad.lan.bridge.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import pad.lan.bridge.BridgeRuntime
import pad.lan.bridge.R
import pad.lan.bridge.Screen
import pad.lan.bridge.net.XboxConsole

private val Bg = Color(0xFF0F172A)
private val Card = Color(0xFF1B2336)
private val Raised = Color(0xFF272F42)
private val Line = Color(0xFF334155)
private val Fg = Color(0xFFF8FAFC)
private val Muted = Color(0xFF94A3B8)
private val Green = Color(0xFF22C55E)
private val OnGreen = Color(0xFF0F172A)
private val Danger = Color(0xFFFCA5A5)
private val Stop = Color(0xFFB91C1C)
private val Shape = RoundedCornerShape(16.dp)

class MainActivity : ComponentActivity() {
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    private val userTouch = MutableStateFlow(0)

    @Volatile
    private var screenDimmed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 33 || Build.VERSION.SDK_INT >= 31) {
            val needed = buildList {
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
                if (Build.VERSION.SDK_INT >= 31 &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                }
            }
            if (needed.isNotEmpty()) notifications.launch(needed.toTypedArray())
        }
        val runtime = BridgeRuntime.from(this)
        setContent {
            val screen by runtime.screen.collectAsState()
            val live = screen is Screen.Live
            val touch by userTouch.collectAsState()
            var dimmed by remember { mutableStateOf(false) }
            LaunchedEffect(live, touch) {
                if (!live) {
                    dimmed = false
                    return@LaunchedEffect
                }
                dimmed = false
                delay(30_000)
                dimmed = true
            }
            SideEffect {
                screenDimmed = live && dimmed
                applyLiveWindow(live, dimmed)
            }
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
                    Box(Modifier.fillMaxSize()) {
                        Home(screen, runtime)
                        if (live && dimmed) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(Color.Black)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClickLabel = "Show the controls",
                                        onClick = { noteTouch() },
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return super.dispatchTouchEvent(event)
        if (event.actionMasked != MotionEvent.ACTION_DOWN) {
            if (screenDimmed) return true
            return super.dispatchTouchEvent(event)
        }
        val wasDimmed = screenDimmed
        noteTouch()
        if (wasDimmed) return true
        return super.dispatchTouchEvent(event)
    }

    private fun noteTouch() {
        userTouch.value = userTouch.value + 1
    }

    private fun applyLiveWindow(live: Boolean, dimmed: Boolean) {
        if (live) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val attributes = window.attributes
        attributes.screenBrightness = if (live && dimmed) {
            0f
        } else {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        window.attributes = attributes
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = !dimmed
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (live && dimmed) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (BridgeRuntime.from(this).onKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (BridgeRuntime.from(this).onMotion(event)) return true
        return super.onGenericMotionEvent(event)
    }
}

@Composable
private fun Home(screen: Screen, runtime: BridgeRuntime) {
    val motion = motionEnabled()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(top = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Brand()
            when (screen) {
                is Screen.SignedOut -> SignedOut(screen, runtime, motion)
                is Screen.Code -> Code(screen, motion)
                is Screen.Consoles -> Consoles(screen, runtime, motion)
                is Screen.Live -> Live(screen)
            }
        }
        if (screen is Screen.Live) {
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 12.dp),
            ) {
                StopButton(runtime::disconnect)
            }
        }
    }
}

@Composable
private fun Brand() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Lan Pad" },
    ) {
        Image(
            painter = painterResource(R.drawable.ic_mark),
            contentDescription = null,
            modifier = Modifier.size(44.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Lan Pad", color = Fg, fontSize = 28.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Controller bridge", color = Muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SignedOut(screen: Screen.SignedOut, runtime: BridgeRuntime, motion: Boolean) {
    Panel {
        Text(
            "Sends a Bluetooth or USB controller to your Xbox. The TV keeps the picture and the sound.",
            color = Fg,
            fontSize = 16.sp,
            lineHeight = 22.sp,
        )
    }
    ErrorText(screen.error)
    if (screen.busy) {
        Waiting("Checking the saved sign-in", motion)
    } else {
        PrimaryButton("Sign in with Microsoft", runtime::signIn)
    }
}

@Composable
private fun Code(screen: Screen.Code, motion: Boolean) {
    Text("Enter this code at microsoft.com/link", color = Fg, fontSize = 16.sp, lineHeight = 22.sp)
    Text(
        screen.code,
        color = Fg,
        fontSize = 36.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        letterSpacing = 3.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(Shape)
            .background(Card)
            .border(1.dp, Line, Shape)
            .padding(vertical = 20.dp, horizontal = 16.dp)
            .semantics { contentDescription = "Sign-in code ${screen.code}" },
    )
    val context = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        QuietButton("Copy code", Modifier.weight(1f)) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Xbox sign-in code", screen.code))
        }
        QuietButton("Open link", Modifier.weight(1f)) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(screen.url)))
        }
    }
    Waiting("Waiting for Microsoft", motion)
    ErrorText(screen.error)
}

@Composable
private fun Consoles(screen: Screen.Consoles, runtime: BridgeRuntime, motion: Boolean) {
    Text(
        screen.gamertag,
        color = Fg,
        fontSize = 20.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    if (screen.consoles.isEmpty() && !screen.busy) {
        Panel {
            Text(
                "No console showed up. On the Xbox, turn on Settings, Devices & connections, Remote features.",
                color = Muted,
                fontSize = 16.sp,
                lineHeight = 22.sp,
            )
        }
    }
    screen.consoles.forEach { console ->
        ConsoleCard(console) { runtime.connect(console) }
    }
    ErrorText(screen.error)
    if (screen.busy) Waiting("Looking for consoles", motion)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        QuietButton("Refresh", Modifier.weight(1f), onClick = runtime::refreshConsoles)
        QuietButton("Sign out", Modifier.weight(1f), Danger, runtime::signOut)
    }
}

@Composable
private fun ConsoleCard(console: XboxConsole, onConnect: () -> Unit) {
    Panel {
        Text(
            console.name,
            color = Fg,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "${consoleLabel(console.type)} · ${console.state}",
            color = Muted,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        PrimaryButton("Connect", onConnect)
    }
}

@Composable
private fun Live(screen: Screen.Live) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .background(Green, CircleShape)
                    .semantics { contentDescription = "Connected" },
            )
            Text(
                screen.consoleName,
                color = Fg,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(screen.status, color = Fg, fontSize = 16.sp)
        Text("Picture and sound stay on the TV", color = Green, fontSize = 16.sp)
        Readout("Controller", screen.controller)
        Readout("Held", screen.held)
        Readout("Sticks", screen.sticks)
        Text("${screen.packets} reports sent", color = Muted, fontSize = 14.sp)
    }
    Text(
        "The screen goes dark after 30 seconds. Touch it to bring the controls back. Leave Lan Pad open so button presses keep arriving. A DualSense on a data USB cable plays trigger rumble from the game.",
        color = Muted,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    )
    val context = LocalContext.current
    var guideReady by remember { mutableStateOf(GuideKeyService.enabled(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                guideReady = GuideKeyService.enabled(context)
                BridgeRuntime.from(context).rescanPads()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (!guideReady) {
        Panel {
            Text(
                "The controller Xbox button still opens the Android home screen.",
                color = Fg,
                fontSize = 16.sp,
                lineHeight = 22.sp,
            )
            QuietButton("Keep the Xbox button here", Modifier.fillMaxWidth()) {
                GuideKeyService.openSettings(context)
            }
        }
    }
}

@Composable
private fun Readout(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = Muted, fontSize = 12.sp)
        Text(
            value,
            color = Fg,
            fontSize = 16.sp,
            fontFamily = FontFamily.Monospace,
            lineHeight = 22.sp,
        )
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Shape)
            .background(Card)
            .border(1.dp, Line, Shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = { content() },
    )
}

@Composable
private fun PrimaryButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = OnGreen),
    ) {
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StopButton(onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Stop, contentColor = Color.White),
    ) {
        Text("Stop", fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun QuietButton(
    label: String,
    modifier: Modifier = Modifier,
    color: Color = Fg,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Raised, contentColor = color),
    ) {
        Text(label, fontSize = 16.sp, maxLines = 1)
    }
}

@Composable
private fun Waiting(label: String, motion: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (motion) {
            CircularProgressIndicator(color = Green, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        }
        Text(label, color = Muted, fontSize = 16.sp)
    }
}

@Composable
private fun ErrorText(error: String?) {
    if (error.isNullOrBlank()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Shape)
            .background(Card)
            .border(1.dp, Color(0xFF7F1D1D), Shape)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_alert),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
        )
        Text(error, color = Danger, fontSize = 16.sp, lineHeight = 22.sp)
    }
}

private fun consoleLabel(type: String): String {
    val raw = type.ifBlank { "Xbox" }
    return raw.replace(Regex("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])"), " ")
}

@Composable
private fun motionEnabled(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
}
