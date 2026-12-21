package local.wearshifter.androidmouse

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import local.wearshifter.core.*

private enum class Sheet { CONNECTION, SETTINGS, DEVICES, TUNING, GUIDE, MICROPHONE, SPEECH_PACK }

internal val mouseColors = darkColorScheme(
    primary = Gold, onPrimary = OnGold, background = Graphite, onBackground = Ink,
    surface = SheetColor, onSurface = Ink, surfaceTint = Gold,
    secondaryContainer = Color(0xff41454d), onSecondaryContainer = Ink,
    primaryContainer = Color(0xff53462c), onPrimaryContainer = GoldText,
    surfaceVariant = Color(0xff313740), onSurfaceVariant = Muted, outline = Color(0xff69717c)
)

@OptIn(ExperimentalMaterial3Api::class)
class MainActivity : ComponentActivity() {
    private lateinit var controller: MouseController
    private val homeRemote = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode==RESULT_OK) controller.setConnectionMethod(ConnectionMethod.HID,showTv=true)
    }
    private var sheet by mutableStateOf<Sheet?>(null)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { controller.permissionsChanged() }
    private val enableBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { controller.permissionsChanged() }
    private val discoverable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { controller.permissionsChanged() }
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        // 权限框会中断手势。授权本身不开始录音。
        if (allowed) Toast.makeText(this, "已允许麦克风，按住说话或轻点持续听写", Toast.LENGTH_SHORT).show()
        else sheet = Sheet.MICROPHONE
    }

    private fun requestDiscoverable() {
        if (!controller.hasPermissions()) permissions.launch(controller.requiredPermissions())
        else discoverable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, HidTuning.DISCOVERABLE_SECONDS))
    }

    private fun toggleControl() {
        when {
            controller.state.direct && !controller.state.connected && controller.network.saved==null -> sheet=Sheet.CONNECTION
            controller.state.direct -> controller.toggleMotion()
            !controller.hasPermissions() -> permissions.launch(controller.requiredPermissions())
            !controller.bluetoothEnabled() -> enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            else -> controller.toggleMotion()
        }
    }

    private fun activePad(state: MouseState) =
        state.running && state.connected && state.inputMode == InputMode.TOUCHPAD &&
            !state.voiceActive && !state.remotePanel && sheet == null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // 滑动直接按触摸采样分发，避免额外等到下一次界面绘制。键盘和设置保留默认行为。
        if (event.actionMasked == MotionEvent.ACTION_DOWN && ::controller.isInitialized && activePad(controller.state)) {
            window.decorView.requestUnbufferedDispatch(event)
        }
        return super.dispatchTouchEvent(event)
    }

    private fun beginSpeech(): Boolean {
        if (!SpeechPack.present(this)) {
            sheet = Sheet.SPEECH_PACK
            return false
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            microphone.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        return controller.startDictation()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = MouseController(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContent {
            val state = controller.state
            val hid = controller.hidState
            val universal = state.method == ConnectionMethod.HID
            val keyboard = state.voiceMode == VoiceMode.KEYBOARD
            val padActive = activePad(state)
            LaunchedEffect(padActive) {
                // 只对当前窗口申请同分辨率的高刷新率，暂停或编辑文字时交回系统选择。
                val display = window.decorView.display ?: return@LaunchedEffect
                val mode = display.mode
                val requested = if (padActive) display.supportedModes
                    .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
                    .maxOfOrNull { it.refreshRate } ?: 0f else 0f
                val attrs = window.attributes
                if (attrs.preferredRefreshRate != requested) {
                    attrs.preferredRefreshRate = requested
                    window.attributes = attrs
                }
            }
            LaunchedEffect(keyboard) {
                if (!keyboard) WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
            }
            LaunchedEffect(state.running, universal, state.voiceActive, state.networkPairing) {
                if (state.running || universal || state.voiceActive || state.networkPairing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            LaunchedEffect(universal, hid.setup) {
                if (universal && !controller.hidSetupCompleted && hid.setup != HidSetup.COMPLETE && sheet == null) sheet = Sheet.GUIDE
                if ((hid.setup == HidSetup.COMPLETE || !universal) && sheet == Sheet.GUIDE) sheet = null
            }
            BackHandler(enabled = state.voiceActive) {
                when {
                    state.dictating -> controller.cancelDictation()
                    keyboard -> controller.keyboardHidden()
                    else -> controller.finishVoice()
                }
            }
            MaterialTheme(colorScheme = mouseColors) {
                CompositionLocalProvider(LocalCharacters provides rememberCharacters()) {
                    MouseScreen(controller, state, ::toggleControl, ::beginSpeech) { sheet = it }
                }
                if (keyboard) VoiceKeyboard(controller)
                state.comparison?.let { code ->
                    AlertDialog(onDismissRequest = { controller.answerNetwork(code,false) },
                        title = { Text("核对电脑配对码") },
                        text = {
                            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                Text(code, fontSize=32.sp, color=Gold, fontWeight=FontWeight.Bold, letterSpacing=5.sp)
                                Text("确认电脑显示相同的六位码，再在手机和电脑上分别点允许。")
                            }
                        },
                        confirmButton = { TextButton(onClick={controller.answerNetwork(code,true)}) { Text("一致，允许") } },
                        dismissButton = { TextButton(onClick={controller.answerNetwork(code,false)}) { Text("取消") } })
                }
                val dismiss = { sheet = null }
                when (val page = sheet) {
                    null -> Unit
                    Sheet.GUIDE -> HidSetupDialog(hid, { permissions.launch(controller.requiredPermissions()) },
                        { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }, ::requestDiscoverable,
                        { sheet = Sheet.DEVICES }, controller::retryHid, dismiss)
                    Sheet.DEVICES -> HidDevicesDialog(hid, controller::selectHid, {
                        controller.forgetHid(it)
                        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }, ::requestDiscoverable, controller::retryHid, dismiss)
                    Sheet.TUNING -> HidSettingsDialog(controller.hidSettings, controller::setHidSettings, dismiss)
                    Sheet.SPEECH_PACK -> SpeechPackDialog(dismiss)
                    Sheet.MICROPHONE -> AlertDialog(onDismissRequest = dismiss, title = { Text("需要麦克风权限") },
                        text = { Text("听写在手机上离线完成。请在应用权限里允许麦克风，或继续使用键盘。") },
                        confirmButton = { TextButton(onClick = {
                            dismiss()
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                        }) { Text("应用设置") } },
                        dismissButton = { TextButton(onClick = dismiss) { Text("稍后") } })
                    else -> ModalBottomSheet(
                        onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        containerColor = SheetColor, contentColor = Ink
                    ) {
                        Options(page, state, controller, { sheet = it }, {
                            sheet=null
                            homeRemote.launch(Intent(this@MainActivity,UniversalControlActivity::class.java))
                        }) {
                            startActivity(Intent().setClassName(this@MainActivity, "$packageName.ImeProbeActivity"))
                        }
                    }
                }
            }
        }
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::controller.isInitialized && (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) &&
            controller.volumeKey(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount, event.eventTime)) return true
        return super.dispatchKeyEvent(event)
    }
    override fun onStart(){super.onStart();controller.setForeground(true);if(controller.state.method==local.wearshifter.core.ConnectionMethod.HID||controller.state.running)window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
    override fun onPause(){controller.pauseBeforeBackground();super.onPause()}
    override fun onStop(){controller.setForeground(false);window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);super.onStop()}
    override fun onDestroy(){controller.close();super.onDestroy()}
}

@Composable
private fun MouseScreen(
    controller: MouseController, state: MouseState, toggle: () -> Unit, speak: () -> Boolean, open: (Sheet) -> Unit
) {
    val universal = state.method == ConnectionMethod.HID
    val keyboard = state.voiceMode == VoiceMode.KEYBOARD
    val wizard = controller.aim.calibrating
    BackHandler(enabled = wizard) { controller.aim.cancel() }
    BackHandler(enabled = !wizard && controller.aiming && controller.aim.configuring && !state.voiceActive) {
        if (state.running) controller.useScreen() else controller.aim.stop()
    }
    val mouseEnabled = state.connected && state.running && state.eventsSupported && !state.switching
    val canToggle = !state.voiceActive && !state.switching && !controller.dedicatedHandshaking
    val action = when {
        !state.direct && !controller.hasPermissions() -> "授权并连接"
        !state.direct && !controller.bluetoothEnabled() -> "开启蓝牙"
        state.running -> "暂停鼠标"
        state.switching || controller.dedicatedHandshaking -> "连接中"
        !state.connected -> "重新连接"
        else -> "继续控制"
    }
    val active = state.dictating
    var gesture by remember { mutableStateOf(TalkAction.HOLD) }
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(
        listOf(Color(0xff2a3038), Graphite, Color(0xff20252c))
    )), contentAlignment = Alignment.Center) {
        Column(Modifier.safeDrawingPadding().widthIn(max = 580.dp).fillMaxSize()
            .padding(horizontal = if (state.voiceActive) 14.dp else 11.dp)
            .padding(top = 5.dp, bottom = if (keyboard) 5.dp else 9.dp)) {
            if (!keyboard) {
                Row(Modifier.fillMaxWidth().padding(horizontal = if (state.voiceActive) 0.dp else 6.dp).height(59.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row(Modifier.weight(1f).height(52.dp).clip(ToolShape)
                        .clickable(enabled = !state.voiceActive && !wizard) { open(Sheet.CONNECTION) },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CatBadge()
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                val name = if (universal) controller.hidState.peers.firstOrNull { it.connected }?.name ?: "通用鼠标" else state.computerTitle
                                Text(name, Modifier.weight(1f, fill = false), fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                                    color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Glyph(Mark.DOWN, 14.dp, Muted)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.size(6.dp).background(if (state.connected) Color(0xff7bd5bb) else Color(0xffffbc70), CircleShape))
                                Text(when {
                                    !state.connected || state.switching -> state.status
                                    state.nativeHid -> "已连接 · 蓝牙 HID"
                                    state.direct && state.cable != CableState.ACTIVE -> "已连接 · 局域网"
                                    state.cable == CableState.ACTIVE -> "已连接 · USB"
                                    state.wifi == WifiState.ACTIVE -> "Wi-Fi + 蓝牙补偿"
                                    else -> "已连接 · 蓝牙"
                                },
                                    fontSize = 12.sp, lineHeight = 17.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    RoundAction(if (state.running || state.voiceActive) Mark.PAUSE else Mark.PLAY, action, canToggle,
                        active = !state.running && !state.voiceActive, small = true, action = toggle)
                    RoundAction(Mark.SETTINGS, "遥控设置", enabled = !state.voiceActive && !wizard, small = true) { open(Sheet.SETTINGS) }
                }
            }
            if (!state.voiceActive) {
                Spacer(Modifier.height(7.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).height(47.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    listOf(InputMode.TOUCHPAD, InputMode.GYROSCOPE).forEach { mode ->
                        val selected = mode == state.inputMode
                        val shape = RoundedCornerShape(16.dp)
                        val touch = mode == InputMode.TOUCHPAD
                        Row(Modifier.weight(1f).fillMaxHeight().clip(shape)
                            .background(if (selected) Color(0xff44484e) else Color(0x5c10141a))
                            .border(1.dp, if (selected) Color(0x70f7c569) else Hairline, shape)
                            .semantics { this.selected = selected }.clickable(!state.switching && !state.voiceActive && !wizard, role = Role.Tab) {
                                controller.setInputMode(mode)
                            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                            Glyph(if (touch) Mark.PAD else Mark.GYRO, 20.dp, if (selected) GoldText else Muted)
                            Spacer(Modifier.width(8.dp))
                            Text(if (touch) "触控板" else "陀螺仪", fontSize = 15.sp, color = if (selected) GoldText else Muted,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
                        }
                    }
                }
            }
            val message = state.inputProblem ?: state.error ?: when {
                state.waitingForFocus -> "正在连接电脑输入框，可以继续输入…"
                !universal && state.connected && !state.voiceSupported -> "请更新电脑接收端以使用听写"
                else -> null
            }
            if (message != null) Text(message, Modifier.padding(top = 5.dp), color = if (state.waitingForFocus) Gold else Color(0xffffc69c),
                maxLines = 3, fontSize = 12.sp, lineHeight = 17.sp, overflow = TextOverflow.Ellipsis)
            Box(Modifier.fillMaxWidth().weight(1f).padding(vertical = if (keyboard) 4.dp else 12.dp)) {
                when {
                    active -> ListeningPanel(controller, state, gesture)
                    state.voiceActive -> DraftPanel(controller, state)
                    universal && state.remotePanel -> RemotePanel(controller, mouseEnabled, controller.hidState.boot, Modifier.fillMaxSize())
                    controller.aiming && (wizard || controller.aim.configuring) -> AimSetup(controller)
                    else -> TouchPanel(controller, state, mouseEnabled, canToggle, action, toggle)
                }
            }
            if (universal && state.remotePanel && !state.voiceActive) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { controller.setRemotePanel(!state.remotePanel) }, modifier = Modifier.weight(1f)) {
                        Text(if (state.remotePanel) "触摸区" else "电视遥控")
                    }
                    OutlinedButton(onClick = { open(Sheet.DEVICES) }, modifier = Modifier.weight(1f)) { Text("设备管理") }
                }
            } else if (!wizard) {
                VoiceControls(controller, state, gesture, { gesture = it }, speak)
            }
        }
    }
}

@Composable
private fun TouchPanel(
    controller: MouseController, state: MouseState, enabled: Boolean, canToggle: Boolean, action: String, toggle: () -> Unit
) {
    val scene = remember { PointerScene() }
    var touching by remember { mutableStateOf(false) }
    val mode = state.inputMode
    val dragging = PointerButton.LEFT in state.pressed
    LaunchedEffect(mode, enabled, controller.centerCount) { scene.recenter() }
    Column(Modifier.fillMaxSize().clip(PanelShape).background(PadSurface).border(1.dp, Hairline, PanelShape)) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val pad = Modifier.fillMaxSize()
                .semantics {
                    contentDescription = "触摸区：单指点按左键，双指点按右键，按住约三百毫秒拖拽，上下或左右滑动滚动"
                    if (!enabled) disabled()
                    onClick("左键点按") { if (enabled) { controller.accessibleClick(PointerButton.LEFT); true } else false }
                    customActions = listOf(CustomAccessibilityAction("右键点按") {
                        if (enabled) { controller.accessibleClick(PointerButton.RIGHT); true } else false
                    })
                }
                .pointerInput(enabled, mode) {
                    if (enabled) awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        touching = true
                        controller.beginTouch(viewConfiguration.touchSlop, density)
                        controller.touchFrame(down.uptimeMillis, currentEvent.changes.map {
                            TouchContact(it.id.value, it.position.x, it.position.y, it.pressed)
                        })
                        currentEvent.changes.forEach { it.consume() }
                        try {
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.any { it.isConsumed }) break
                                if (event.changes.size == 1 && mode == InputMode.TOUCHPAD) {
                                    val change = event.changes.first()
                                    val delta = change.position - change.previousPosition
                                    scene.move(delta, size, controller.state.speed, change.uptimeMillis)
                                }
                                controller.touchFrame(event.changes.first().uptimeMillis, event.changes.map {
                                    TouchContact(it.id.value, it.position.x, it.position.y, it.pressed)
                                })
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        } finally { touching = false; controller.cancelTouch() }
                    }
                }
            PointerArt(scene, mode == InputMode.GYROSCOPE, touching || dragging, state.calibrating, enabled, pad)
            if (mode==InputMode.GYROSCOPE && controller.supportsAim) {
                AimModeControl(controller,state,Modifier.align(Alignment.TopStart))
            }
            if (!enabled) {
                Button(onClick = toggle, enabled = canToggle,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (state.showHints) 72.dp else 20.dp).height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xff393e45), contentColor = GoldText),
                    border = BorderStroke(1.dp, Gold.copy(alpha = .45f))) {
                    Glyph(Mark.PLAY, 18.dp, Gold)
                    Spacer(Modifier.width(6.dp))
                    Text(action, fontSize = 15.sp)
                }
            }
            val showCalibration = enabled && mode == InputMode.GYROSCOPE
            if (showCalibration) {
                val row=Modifier.align(Alignment.BottomCenter).padding(bottom=15.dp)
                if (controller.aiming) AimCalibrationButtons(controller,state,row)
                else CalibrationButton(controller,state,row)
            }
            val settling = controller.aiming && controller.aim.settling
            if (state.showHints || state.calibrating || settling) {
                val hint = when {
                    settling -> "握稳手机，自动对齐中心"
                    state.timedCalibration -> "请摆正手机 · 稍后自动恢复"
                    state.calibrating -> "光标已固定 · 摆正手机后松开"
                    !enabled -> if (state.connected) "鼠标已暂停" else "点左上角可切换连接方式"
                    dragging -> "拖拽中 · 抬起松开"
                    mode == InputMode.TOUCHPAD -> "单指轻点左击 · 双指轻点右击"
                    else -> "转动手机 · 单指左击 · 双指右击"
                }
                Text(hint, Modifier.align(Alignment.BottomCenter).padding(bottom = if (showCalibration) 72.dp else 21.dp),
                    color = Muted, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun CalibrationButton(controller: MouseController, state: MouseState, modifier: Modifier) {
    val active = state.calibrating
    Row(modifier.width(144.dp).height(46.dp).clip(CircleShape)
        .background(if (active) ActiveGlass else Glass).border(1.dp, if (active) Gold else Hairline, CircleShape)
        .semantics(mergeDescendants = true) {
            role = Role.Button
            onClick("校准握姿，光标固定一秒半") {
                controller.beginCalibration().also { if (it) controller.releaseCalibration(tapped = true) }
            }
        }
        .pointerInput(controller) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                if (!controller.beginCalibration()) return@awaitEachGesture
                var released = false
                try {
                    // 按住调整时允许手指滑出按钮，始终等原手指松开。
                    while (true) {
                        val point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        point.consume()
                        if (!point.pressed) {
                            controller.releaseCalibration(point.uptimeMillis - down.uptimeMillis < 300)
                            released = true
                            break
                        }
                    }
                } finally {
                    if (!released) controller.finishCalibration(cancelled = true)
                }
            }
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Glyph(Mark.AIM, 20.dp, if (active) Ink else Gold)
        Spacer(Modifier.width(7.dp))
        Text(if (active) "校准中" else "按住校准", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ComputerSelector(state: MouseState, controller: MouseController) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var peers by remember { mutableStateOf(controller.pairedComputers()) }
    val selected = peers.firstOrNull { it.address == state.selectedComputer }
    val enabled = !state.switching && !state.voiceActive
    Column(Modifier.fillMaxWidth().clip(ToolShape).background(Glass)) {
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled) {
            peers = controller.pairedComputers()
            expanded = !expanded
        }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (state.direct) "改用蓝牙连接" else "已配对的电脑", color = Ink, fontSize = 15.sp)
                Text(if (state.direct) "蓝牙配对或自动查找 Mac" else selected?.name ?: if (state.selectedComputer == null) "自动查找 Mac · 点此选择 Windows" else "请检查系统蓝牙配对",
                    color = GoldText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Glyph(if (expanded) Mark.UP else Mark.DOWN, color = Gold)
        }
        if (expanded) {
            fun choose(address: String?) {
                controller.selectComputer(address)
                expanded = false
            }
            @Composable fun ComputerRow(name: String, address: String?) {
                Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { choose(address) }
                    .padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    if (!state.direct && state.selectedComputer == address) Glyph(Mark.CHECK, color = Gold)
                }
            }
            ComputerRow("自动查找 Mac", null)
            peers.forEach { peer ->
                ComputerRow(peer.name + "  ·  " + peer.address.replace(":", "").takeLast(4), peer.address)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("系统蓝牙配对", color = Gold) }
                TextButton(onClick = { peers = controller.pairedComputers() }) { Text("刷新", color = Gold) }
            }
        }
    }
}

@Composable
private fun Options(page: Sheet, state: MouseState, controller: MouseController, open: (Sheet?) -> Unit,
                    openHomeRemote: () -> Unit, probe: () -> Unit) {
    val universal = state.method == ConnectionMethod.HID
    val connection = page == Sheet.CONNECTION
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (connection) "设备与连接" else "遥控设置", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            RoundAction(Mark.CLOSE, "关闭", small = true) { open(null) }
        }
        if (connection) {
            Text(when {
                state.connected && state.nativeHid -> "已连接 · 蓝牙 HID"
                state.cable == CableState.ACTIVE -> "已连接 · USB"
                state.wifi == WifiState.ACTIVE -> "已连接 · Wi-Fi + 蓝牙补偿"
                else -> state.status
            }, color = if (state.connected) Color(0xff60deb6) else Muted, fontSize = 14.sp)
            listOf(ConnectionMethod.DEDICATED, ConnectionMethod.HID).forEach { method ->
                val dedicated = method == ConnectionMethod.DEDICATED
                Row(Modifier.fillMaxWidth().clip(ToolShape).background(Glass)
                    .clickable(!state.switching && (dedicated || Build.VERSION.SDK_INT >= 28)) {
                        if (!dedicated) open(null)
                        controller.setConnectionMethod(method)
                    }.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Glyph(if (dedicated) Mark.DEVICE else Mark.MOUSE, color = Gold)
                    Column(Modifier.weight(1f)) {
                        Text(if (dedicated) "电脑专用方式" else "通用鼠标（HID）", color = Ink, fontSize = 15.sp)
                        Text(if (dedicated) "鼠标、离线听写和键盘" else "蓝牙鼠标、电脑听写和电视遥控", color = Muted, fontSize = 12.sp)
                    }
                    if (state.method == method) Glyph(Mark.CHECK, color = Gold)
                }
            }
            Row(Modifier.fillMaxWidth().clip(ToolShape).background(Glass)
                .clickable(!state.switching && !state.voiceActive,role=Role.Button,onClick=openHomeRemote).padding(16.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Glyph(Mark.REMOTE,color=Gold)
                Column(Modifier.weight(1f)) {
                    Text("通用控制",color=Ink,fontSize=15.sp)
                    Text("空调、电视、投影仪等家电遥控",color=Muted,fontSize=12.sp)
                }
                Glyph(Mark.RIGHT,18.dp,Muted)
            }
            if (!universal) {
                NetworkSelector(state,controller)
                ComputerSelector(state,controller)
            }
            Text("Windows 打开「灵匣鼠标」并授权本手机，Mac 打开 WatchMouse。听写和键盘需要在电脑端允许接收输入。", color = Muted, fontSize = 13.sp)
            if (universal) TextButton(onClick = { controller.setRemotePanel(!state.remotePanel); open(null) }) {
                Text(if (state.remotePanel) "返回鼠标" else "电视遥控")
            }
            if (!state.direct && !state.remotePanel && (universal || state.connected)) {
                if (state.wifiCapable || universal) {
                    Text("鼠标传输方式", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Row(Modifier.fillMaxWidth().height(47.dp).clip(ToolShape).background(Glass).padding(4.dp)) {
                        LinkPreference.entries.forEach { mode ->
                            val chosen = mode == state.link
                            Box(Modifier.weight(if (mode == LinkPreference.WIFI) 1.32f else 1f)
                                .fillMaxHeight().clip(RoundedCornerShape(12.dp))
                                .then(if (chosen) Modifier.background(ActiveGlass) else Modifier)
                                .semantics { selected = chosen }
                                .clickable(enabled = !state.switching && !state.voiceActive, role = Role.Tab) {
                                    controller.setLink(mode)
                                }, contentAlignment = Alignment.Center) {
                                Text(when (mode) {
                                    LinkPreference.AUTO -> "有线优先"
                                    LinkPreference.WIFI -> "优先 Wi-Fi"
                                    LinkPreference.BLUETOOTH -> "仅蓝牙"
                                }, color = if (chosen) Ink else Muted, fontSize = 14.sp, maxLines = 1)
                            }
                        }
                    }
                    Text(when (state.link) {
                        LinkPreference.AUTO -> "先用 USB，无线时优先 Wi-Fi，卡顿时由蓝牙补偿。Wi-Fi 不可用时自动回到蓝牙。"
                        LinkPreference.WIFI -> "插线时也用 Wi-Fi，卡顿时由蓝牙补偿。无法连接时回到蓝牙。"
                        LinkPreference.BLUETOOTH -> "仅使用蓝牙，不启用 Wi-Fi 和 USB 加速。"
                    }, color = Muted, fontSize = 12.sp)
                } else if (!state.extendedInput) {
                    Text("更新 WatchMouse 后可使用全选、发送和 USB 加速", color = Muted, fontSize = 13.sp)
                }
                if (universal && state.link != LinkPreference.BLUETOOTH) {
                    Text(when {
                        state.hidPermission == HidPermission.UNAVAILABLE -> "接收端暂时无法控制光标，已使用蓝牙 HID。请检查电脑端的鼠标控制开关。"
                        state.hidPermission == HidPermission.UNKNOWN -> "Windows 灵匣鼠标和 Mac WatchMouse 1.5 以上支持自动加速。其他设备照常使用蓝牙 HID。"
                        else -> "通用模式沿用手机上的鼠标调校。"
                    }, color = Muted, fontSize = 12.sp)
                }
                if (state.extendedInput && state.link != LinkPreference.BLUETOOTH && (!universal || state.hidPermission == HidPermission.AVAILABLE)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(when {
                            state.nativeHid && (state.cable == CableState.ACTIVE || state.wifi == WifiState.ACTIVE) -> "当前操作结束后启用加速"
                            state.cable == CableState.ACTIVE -> "USB 加速已连接"
                            state.cable == CableState.CONNECTING -> "正在检查数据线…"
                            state.wifi == WifiState.ACTIVE -> "Wi-Fi 加速已连接"
                            state.wifi == WifiState.CONNECTING -> "正在连接局域网…"
                            state.wifi == WifiState.UNAVAILABLE -> "使用蓝牙中，请检查两端的局域网连接和权限"
                            !state.wifiCapable -> "更新 WatchMouse 可使用 Wi-Fi 加速"
                            else -> "正在使用蓝牙"
                        }, Modifier.weight(1f), color = Muted, fontSize = 13.sp)
                        if (state.wifi == WifiState.UNAVAILABLE)
                            TextButton(onClick = controller::tryWifi) { Text("重试") }
                        if (state.link == LinkPreference.AUTO && (state.cable == CableState.IDLE || state.cable == CableState.UNAVAILABLE))
                            TextButton(onClick = controller::tryCable) { Text("检测 USB") }
                    }
                }
            }
            Text("传输速率  ${state.packetsPerSecond} 包/秒", color = Muted, fontSize = 12.sp)
        } else {
            val aiming=controller.aiming
            val showSpeed=if (aiming) controller.aim.uniform else !universal
            if (showSpeed) {
                val speed=if (aiming) controller.aim.speed else state.speed
                val applySpeed=if (aiming) controller.aim::setPointerSpeed else controller::setSpeed
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (aiming) "指向速度" else "指针速度", Modifier.weight(1f))
                    Slider(speed, applySpeed, modifier = Modifier.weight(1.25f), valueRange = .3f..1.8f, steps = 29)
                    TextButton(onClick = { applySpeed(if (aiming) AimResponse.DEFAULT_SPEED.toFloat() else 1f) }) {
                        Text("%.0f%%".format(speed * 100))
                    }
                }
            }
            FlagOption("显示手势提示", state.showHints, controller::setHints)
            FlagOption("显示听写文字", state.preview, controller::setPreview)
            Text("手机音量键", fontSize = 15.sp, fontWeight = FontWeight.Medium)
            ChoiceRow(listOf("电脑音量", "鼠标左右键", "手机音量"), state.volumeMode.ordinal) {
                controller.setVolumeMode(VolumeKeyMode.entries[it])
            }
            Text(when (state.volumeMode) {
                VolumeKeyMode.COMPUTER -> when {
                    state.connected && !controller.supportsVolume -> "当前接收端不支持音量控制，可更新电脑端或切换到通用鼠标。"
                    else -> "控制时按音量键调节电脑音量，长按连续调节。暂停或断开后调节手机音量。"
                }
                VolumeKeyMode.MOUSE -> "音量下为左键，音量上为右键，按住可拖拽。"
                VolumeKeyMode.PHONE -> "音量键只调节手机音量。"
            }, color = Muted, fontSize = 13.sp)
            HorizontalDivider(color = Hairline)
            Text("单指轻点左击，双指轻点右击。触控板双指滑动滚动，长按约 0.3 秒可拖拽。", color = Muted, fontSize = 13.sp)
            Text("轻点鼠标区左上角切换指向方式。相对移动时，按住校准可固定光标，轻点固定 1.5 秒。屏幕指向时，可在下方校准中心或四角，点屏幕名称调整防抖。", color = Muted, fontSize = 13.sp)
            Text("长按方向键或退格逐步加速。点全选再退格可清空输入框。完成只收起输入，发送按一次电脑回车。", color = Muted, fontSize = 13.sp)
            Text("按住说话，松开结束。上滑取消，轻点锁定听写。识别在手机本地运行，只向当前电脑传送文字。", color = Muted, fontSize = 13.sp)
            if (BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 34) {
                TextButton(onClick = { open(null); probe() }) { Text("输入法验证", fontSize = 13.sp) }
            }
        }
        if (universal) {
            if (!connection) OutlinedButton(onClick = { open(Sheet.TUNING) }) { Text("通用鼠标调校") }
            OutlinedButton(onClick = { open(Sheet.DEVICES) }) { Text("设备与配对") }
            OutlinedButton(onClick = { open(Sheet.GUIDE) }) { Text("查看连接引导") }
            if (controller.hidState.blocked) TextButton(onClick = controller::retryHid) { Text("重试") }
        }
    }
}

@Composable
private fun FlagOption(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp)
        Switch(checked = checked, onCheckedChange = change,
            colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = OnGold))
    }
}
