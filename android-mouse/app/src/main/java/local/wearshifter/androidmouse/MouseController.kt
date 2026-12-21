package local.wearshifter.androidmouse

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.hardware.*
import android.os.*
import android.util.Log
import androidx.compose.runtime.*
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import local.wearshifter.core.*
import java.util.UUID
import kotlin.math.roundToInt

internal enum class WifiState { IDLE, CONNECTING, ACTIVE, UNAVAILABLE }
internal enum class CableState { IDLE, CONNECTING, ACTIVE, UNAVAILABLE }
internal enum class VoiceMode { CLOSED, EDIT, KEYBOARD, HOLD, LOCKED, DRAIN }

internal data class MouseState(
    val networkMode: Boolean = false,
    val networkPairing: Boolean = false,
    val comparison: String? = null,
    val phoneAddress: String? = null,
    val selectedComputer: String? = null, val windowsHost: Boolean = false,
    val status: String = "等待蓝牙权限", val connected: Boolean = false,
    val running: Boolean = false, val packetsPerSecond: Int = 0, val error: String? = null,
    val eventsSupported: Boolean = false, val volumeMode: VolumeKeyMode = VolumeKeyMode.COMPUTER,
    val inputMode: InputMode = InputMode.GYROSCOPE,
    val method: ConnectionMethod = ConnectionMethod.DEDICATED, val switching:Boolean=false, val remotePanel:Boolean=false,
    val pressed: Set<PointerButton> = emptySet(),
    val cable: CableState = CableState.IDLE,
    val wifi: WifiState = WifiState.IDLE,
    val wifiCapable: Boolean = false,
    val hidPermission: HidPermission = HidPermission.UNKNOWN,
    val hidAccelerated: Boolean = false,
    val calibrating: Boolean = false,
    val timedCalibration: Boolean = false,
    val link: LinkPreference = LinkPreference.AUTO,
    val extendedInput: Boolean = false,
    val voiceSupported: Boolean = false,
    val voiceMode: VoiceMode = VoiceMode.CLOSED,
    val draft: VoiceDraft = VoiceDraft(),
    val speechStart: Long = 0,
    val showHints: Boolean = true,
    val preview: Boolean = true,
    val speed: Float = 1f,
    val voiceFinishing: Boolean = false,
    val voiceSending: Boolean = false,
    val inputProblem: String? = null,
    val waitingForFocus: Boolean = false,
    val voiceCharacters: Int = 0
) {
    val direct get() = method==ConnectionMethod.DEDICATED && networkMode
    val computerTitle get() = when {
        direct -> if (connected) "我的 Windows" else "局域网直连"
        windowsHost -> "我的 Windows"
        connected -> "我的 Mac"
        else -> "我的电脑"
    }
    val nativeHid get() = method == ConnectionMethod.HID && !hidAccelerated
    val voiceActive get() = voiceMode != VoiceMode.CLOSED
    val windowsInput get() = windowsHost || direct
    val listening get() = voiceMode == VoiceMode.HOLD || voiceMode == VoiceMode.LOCKED
    val dictating get() = listening || voiceMode == VoiceMode.DRAIN
}

/** 主线程串行调度：运动、可靠事件、滚动共用一个在途写入（GATT 或 RFCOMM）。 */
@SuppressLint("MissingPermission")
internal class MouseController(
    context: Context,
    private val speech: SpeechInput = OfflineSpeech(context.applicationContext)
) : SensorEventListener {
    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravitySensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val orientation = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private var watchingOrientation = false
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val preferences = context.getSharedPreferences("android-mouse", Context.MODE_PRIVATE)
    val network = LanSelection(this.context, preferences, handler)
    private val serviceID = UUID.fromString(WatchMouseBLE.SERVICE_UUID)
    private val motionID = UUID.fromString(WatchMouseBLE.MOTION_CHARACTERISTIC_UUID)
    private val eventID = UUID.fromString(WatchMouseBLE.EVENT_CHARACTERISTIC_UUID)
    var state by mutableStateOf(MouseState(
        networkMode = preferences.getBoolean("localNetwork", false),
        selectedComputer = preferences.getString("selectedComputer", null),
        link = LinkPreference.entries.firstOrNull { it.name == preferences.getString("link", null) } ?: LinkPreference.AUTO,
        showHints = preferences.getBoolean("showHints", true),
        preview = preferences.getBoolean("voicePreview", true),
        speed = preferences.getFloat("pointerSpeed", 1f),
        method=if(Build.VERSION.SDK_INT>=28)ConnectionMethod.restored(preferences.getString("connectionMethod",null))else ConnectionMethod.DEDICATED,
        volumeMode = VolumeKeyMode.restored(preferences.getString("volumeMode", null)),
        inputMode = InputMode.restored(preferences.getString("inputMode", InputMode.TOUCHPAD.name)))); private set
    private var foreground = false
    private val handshake=DedicatedHandshake()
    val dedicatedHandshaking get()=!universal && handshake.waiting

    private var resumeAfterHidRecovery=false
    private var afterDedicatedClose:(()->Unit)?=null
    private val hid: HidController? = if(Build.VERSION.SDK_INT>=28)HidController(this.context){updateHid(it)}else null
    val hidState get()=if(Build.VERSION.SDK_INT>=28)hid?.state?:HidState()else HidState(status="通用鼠标需要Android9以上")
    val hidSettings get()=if(Build.VERSION.SDK_INT>=28)hid?.settings?:HidSettings()else HidSettings()
    val hidSetupCompleted get()=Build.VERSION.SDK_INT>=28 && hid?.setupCompleted==true
    @get:ChecksSdkIntAtLeast(api=28)
    private val universal get()=Build.VERSION.SDK_INT>=28 && state.method==ConnectionMethod.HID
    private fun updateHid(value:HidState){
        if(!universal)return
        val peer = if (universal) hid?.companionPeer() else null
        if (useClassic && peer != classicPeer) {
            clearVoice("蓝牙设备已变化，本次输入已停止。")
            closeHidLink()
        }
        if(!value.connected && state.running){resumeAfterHidRecovery=foreground;stopSensors()}
        state=state.copy(connected=value.connected,eventsSupported=value.connected,voiceSupported=peer != null,
            status=value.status,error=value.error ?: if (voice != null) state.error else null)
        if (peer != null) {
            prepareSpeech()
            tryHidLink()
        }
        if(value.connected && resumeAfterHidRecovery && foreground && !state.switching){resumeAfterHidRecovery=false;toggleMotion()}
    }
    fun retryHid(){if(universal)hid?.retry()}
    fun selectHid(address:String){if(!universal)return;resumeAfterHidRecovery=false;stopSensors();hid?.select(address)}
    fun forgetHid(address:String){if(!universal)return;resumeAfterHidRecovery=false;stopSensors();hid?.prepareForget(address)}
    fun setHidSettings(value:HidSettings){if(universal)hid?.settings(value)}
    fun setRemotePanel(value: Boolean) {
        if (!universal || voice != null) return
        val resume = state.running
        stopSensors()
        closeHidLink()
        hid?.releaseAll()
        state = state.copy(remotePanel = value)
        if (!value) tryHidLink()
        if (resume) toggleMotion()
    }
    fun remoteKey(key:RemoteKey,down:Boolean){if(!universal)return;if(down&&!canUseButtons)return;hid?.key(key,down);if(down)vibrator?.vibrate(VibrationEffect.createOneShot(InputTuning.HAPTIC_MILLIS,VibrationEffect.DEFAULT_AMPLITUDE))}
    fun remoteMiddle(down:Boolean){if(!universal || (down&&!canUseButtons))return;hid?.middleButton(down);if(down)vibrator?.vibrate(VibrationEffect.createOneShot(InputTuning.HAPTIC_MILLIS,VibrationEffect.DEFAULT_AMPLITUDE))}
    fun remotePulse(key:RemoteKey){remoteKey(key,true);remoteKey(key,false)}
    fun pairedComputers(): List<HidPeer> {
        if (!bluetoothEnabled()) return emptyList()
        return safely(emptyList()) {
            adapter?.bondedDevices.orEmpty().sortedByDescending {
                it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER
            }.map { HidPeer(it.address, it.name ?: "已配对设备", it == classicPeer && state.connected) }
        }
    }

    fun selectComputer(address: String?) {
        if (universal || voice != null || state.switching || closing) return
        if (address != null && !BluetoothAdapter.checkBluetoothAddress(address)) return
        stopSensors()
        stopScan()
        handler.removeCallbacks(retry)
        candidate = null
        closeGatt()
        network.cancel()
        preferences.edit { putString("selectedComputer", address); putBoolean("localNetwork",false) }
        state = state.copy(networkMode=false, selectedComputer = address, status = "正在切换电脑", error = null)
        reconnectCooldown.reset()
        searchStartedAt = null
        wifiCooldownUntil = 0L
        beginSearch()
    }

    fun useNetwork() {
        if (universal || voice != null || state.switching || closing) return
        if (!state.direct) {
            stopSensors()
            stopScan()
            handler.removeCallbacks(retry)
            candidate=null
            closeGatt()
            preferences.edit { putBoolean("localNetwork",true) }
            state=state.copy(networkMode=true, status="请选择局域网电脑", error=null)
            reconnectCooldown.reset()
            searchStartedAt=null
        }
        network.scan()
        if (network.saved!=null && !networkOpen && network.saved?.fromPc!=true) beginSearch()
    }

    fun connectNetwork(pc: LanComputer) {
        if (!foreground || !state.direct || state.switching || voice!=null || closing || state.networkPairing) return
        if (LanClient.privateAddress(pc.address)==null) {
            state=state.copy(error="请输入电脑上显示的局域网 IPv4 地址")
            return
        }
        val saved=network.saved
        val known=saved!=null && !saved.fromPc && (pc.fingerprint==saved.fingerprint || pc.fingerprint==null && pc.address==saved.address)
        stopSensors()
        handler.removeCallbacks(retry)
        closeGatt()
        reconnectCooldown.reset()
        startNetwork(if (known) saved!!.copy(address=pc.address) else pc, !known)
    }

    fun letComputerConnect() {
        if (!foreground || !state.direct || state.switching || voice!=null || closing || state.networkPairing) return
        val saved=network.saved?.takeIf { it.fromPc }
        stopSensors()
        handler.removeCallbacks(retry)
        closeGatt()
        reconnectCooldown.reset()
        startNetwork(saved ?: LanComputer("","Windows",null,true),saved==null)
    }

    fun forgetNetwork() {
        if (!state.direct || state.switching || voice!=null || closing) return
        stopSensors()
        handler.removeCallbacks(retry)
        closeGatt()
        network.save(null)
        state=state.copy(status="请重新选择局域网电脑",error=null)
    }

    fun answerNetwork(code: String, accept: Boolean) {
        if (state.comparison!=code || !state.networkPairing) return
        classic.answer(accept)
        state=state.copy(comparison=null,status=if (accept) "等待电脑确认" else "已取消配对")
    }

    fun cancelNetwork() {
        if (!state.direct || !state.networkPairing) return
        handler.removeCallbacks(retry)
        closeGatt()
        state=state.copy(status="已取消配对",error=null)
    }

    private fun startNetwork(pc: LanComputer, pair: Boolean) {
        if (!foreground || !state.direct || useClassic || closing || state.switching) return
        networkOpen=true
        connectingAt=SystemClock.elapsedRealtime()
        searchStartedAt=connectingAt
        state=state.copy(status=if (pair) "正在请求配对" else "正在连接局域网",networkPairing=pair,error=null)
        classic.connectNetwork(pc,pair,listening={ ip ->
            handler.removeCallbacks(retry)
            state=state.copy(status="等待电脑连接",phoneAddress=ip)
        },verify={ code ->
            handler.removeCallbacks(retry)
            state=state.copy(comparison=code,phoneAddress=null,status="请核对电脑配对码")
        },authorized={ peer ->
            network.save(peer)
            state=state.copy(networkPairing=false, comparison=null, phoneAddress=null, windowsHost=true)
            connectingAt=SystemClock.elapsedRealtime()
            handler.removeCallbacks(retry)
            handler.postDelayed(retry,InputTuning.RECONNECT_MILLIS)
        })
        handler.removeCallbacks(retry)
        handler.postDelayed(retry,InputTuning.RECONNECT_MILLIS)
    }

    fun setConnectionMethod(method:ConnectionMethod, showTv:Boolean=false){
        if (showTv && method==ConnectionMethod.HID && universal) { setRemotePanel(true); return }
        if(state.switching || state.method==method || (method==ConnectionMethod.HID && hid==null))return
        clearVoice();resumeAfterHidRecovery=false;stopSensors();stopScan();handler.removeCallbacks(retry);handler.removeCallbacks(heartbeat)
        state=state.copy(switching=true,status="正在释放并断开当前连接")
        val complete={
            state=state.copy(method=method,switching=false,extendedInput=false,connected=false,eventsSupported=false,remotePanel=showTv && method==ConnectionMethod.HID,error=null)
            preferences.edit().putString("connectionMethod",method.name).apply()
            if(method==ConnectionMethod.HID && Build.VERSION.SDK_INT>=28)hid?.activate(foreground) else if(foreground){beginSearch();handler.postDelayed(heartbeat,InputTuning.HEARTBEAT_MILLIS)}
            Log.i(TAG,"event=connection-method method=$method")
        }
        if(universal) { closeHidLink(); hid?.deactivate{complete()} } else {
            afterDedicatedClose={handler.postDelayed({complete()},HidTuning.DEDICATED_RELEASE_GRACE_MILLIS)}
            if((gatt!=null || useClassic) && state.eventsSupported){closing=true;events.safetyStop(ControlCommand.DISCONNECT);pump();handler.postDelayed(closeAfterSafety,InputTuning.BACKGROUND_RELEASE_MILLIS)}
            else closeGatt()
        }
    }
    private var closing = false
    private val reconnectCooldown = ReconnectCooldown()
    private var scanning = false
    private var gatt: BluetoothGatt? = null
    private var classicPeer:BluetoothDevice?=null
    private var networkOpen=false
    private val useClassic get()=classicPeer!=null || networkOpen
    private val classic=ClassicTransport(this.context,handler,::cursorChanged,::classicConnected,::classicAck){reason->reconnect(reason)}

    private var motionCharacteristic: BluetoothGattCharacteristic? = null
    private var eventCharacteristic: BluetoothGattCharacteristic? = null
    private var voiceCharacteristic: BluetoothGattCharacteristic? = null
    private var volumeCharacteristic: BluetoothGattCharacteristic? = null
    private var classicVolume by mutableStateOf(false)
    private val volumeKeys = VolumeKeys()
    private val volumeOnReceiver get() = if (useClassic) classicVolume && handshake.ready && !state.nativeHid
        else volumeCharacteristic != null
    val supportsVolume get() = volumeOnReceiver || (universal && !hidState.boot)
    private var voice: VoiceSync? = null
    private var resumeAfterVoice = false
    var clearVoiceEditor: (() -> Unit)? = null
    private val voiceSeal = Runnable { voice?.confirmWhenDrained(); pump() }
    private val voiceIdle = Runnable {
        if (state.listening) stopDictation() else if (!state.dictating && state.inputProblem == null) finishVoice()
    }
    private var fromPad = false
    private var afterDictation: (() -> Unit)? = null
    private var moveRemaining = 0
    var level by mutableFloatStateOf(0f)
        private set
    private var speechPrepared = false
    private fun prepareSpeech() {
        if (!speechPrepared && foreground) {
            speechPrepared = true
            speech.prepare()
        }
    }
    fun setHints(enabled: Boolean) {
        preferences.edit { putBoolean("showHints", enabled) }
        state = state.copy(showHints = enabled)
    }
    fun setPreview(enabled: Boolean) {
        preferences.edit { putBoolean("voicePreview", enabled) }
        state = state.copy(preview = enabled)
    }
    fun setSpeed(value: Float) {
        val speed = value.coerceIn(.3f, 1.8f)
        preferences.edit { putFloat("pointerSpeed", speed) }
        state = state.copy(speed = speed)
    }
    private var candidate: BluetoothDevice? = null
    private var connectingAt = 0L
    private var searchStartedAt: Long? = null
    private var gravity: Vector3? = null
    private val stream = PhoneMotionStream()
    private val calibration = GyroCalibration()
    private val events = EventOutbox()
    val aim = AimSession(preferences,handler,
        send = { queue(EventMessage.Aim(it)) },
        point = { events.aimAt(it); pump() },
        buzz = { vibrator?.vibrate(VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE)) })
    val supportsAim get() = state.connected && !state.windowsInput && !state.nativeHid &&
        !state.remotePanel && orientation != null && aim.displays.isNotEmpty()
    val aiming get() = supportsAim && aim.enabled && state.inputMode == InputMode.GYROSCOPE
    private val ownership = ButtonOwnership()
    private val clickGuard = ClickMotionGuard(bufferMillis = InputTuning.MOTION_BUFFER_MILLIS)
    private var touchGestures: TouchGestures? = null
    private val touchToken = "touch:gesture"
    private val longPressTimer = Runnable {
        if (!canUseButtons) cancelTouch()
        else touchGestures?.let { applyGesture(it.advance(SystemClock.uptimeMillis())); scheduleLongPress() }
    }
    fun beginTouch(systemTouchSlop: Float, density: Float) {
        cancelTouch()
        if (canUseButtons) touchGestures = TouchGestures(systemTouchSlop * GestureTuning.TAP_SLOP_MULTIPLIER, inputMode = state.inputMode, density = density, desktopGestures = !universal)
    }
    fun touchFrame(timeMillis: Long, contacts: List<TouchContact>) {
        if (!canUseButtons) { cancelTouch(); return }
        touchGestures?.let { applyGesture(it.frame(timeMillis, contacts)); scheduleLongPress() }
    }
    fun cancelTouch() {
        handler.removeCallbacks(longPressTimer)
        val previous = touchGestures; touchGestures = null
        previous?.let { applyGesture(it.cancel()) }
    }
    private fun scheduleLongPress() {
        handler.removeCallbacks(longPressTimer)
        touchGestures?.deadlineMillis?.let { handler.postDelayed(longPressTimer, (it - SystemClock.uptimeMillis()).coerceAtLeast(0)) }
    }
    private fun applyGesture(actions: List<GestureAction>) {
        for (action in actions) when (action) {
            is GestureAction.Button -> if (action.phase == ButtonPhase.DOWN) press(action.button, touchToken) else release(action.button, touchToken)
            is GestureAction.Scroll -> scroll(action.vertical, action.horizontal, action.twoFinger)
            is GestureAction.Pointer -> if (canUseButtons && state.inputMode == InputMode.TOUCHPAD) {
                val x = action.dx.toDouble()
                val y = action.dy.toDouble()
                if (universal && state.nativeHid) hid?.pointer(x, y)
                else {
                    val delta = if (universal) hidSettings.pointer(x, y, PointerButton.LEFT in state.pressed)
                        else PixelDelta(x * state.speed, y * state.speed)
                    events.addPointer(delta.dx, delta.dy)
                    pump()
                }
            }
            is GestureAction.Action -> if (canUseButtons && !universal) {
                if (action.action != DesktopAction.NAVIGATE_PREVIOUS && action.action != DesktopAction.NAVIGATE_NEXT) {
                    events.discardMovement(); generation++; stream.reset(); clickGuard.press(SystemClock.elapsedRealtimeNanos())
                }
                queue(EventMessage.Action(action.action))
            }
        }
    }
    private data class Flight(val motion: MotionPacket? = null, val event: EventPacket? = null, val generation: Long, val startedAt: Long)
    private var flight: Flight? = null
    private var generation = 0L
    private var submitted = 0
    private var samples = 0
    private var failedWrites = 0
    private var statsStartedAt = SystemClock.elapsedRealtime()
    private val canUseButtons get() = !state.calibrating && (!aiming || aim.ready) && foreground &&
        state.connected && state.running && state.eventsSupported && !closing && !state.switching && voice == null

    private fun canStartVoice() = !state.calibrating && !aim.calibrating && foreground && !state.remotePanel && state.connected && state.eventsSupported &&
        state.voiceSupported && !closing && !state.switching && voice == null

    private fun ensureVoice(): Boolean {
        if (voice != null) return !state.voiceFinishing && state.inputProblem == null
        // 上次被打断的确认不能被下一次会话接收。
        if (!canStartVoice() || flight?.event?.message is EventMessage.Voice) return false
        val companion = if (universal) hid?.companionPeer() ?: return false else null
        resumeAfterVoice = state.running
        stopSensors()
        if (universal) {
            hid?.releaseAll()
            if (useClassic && classicPeer != companion) closeHidLink()
            if (!useClassic) openHidLink(requireNotNull(companion))
            if (handshake.ready) events.safetyStop(ControlCommand.PAUSE)
        } else events.safetyStop(ControlCommand.PAUSE)
        voice = VoiceSync(if (useClassic) ClassicWire.MAX_LENGTH - 1 else VoiceWire.GATT_PACKET_BYTES)
        state = state.copy(voiceMode = VoiceMode.EDIT, voiceCharacters = 0, waitingForFocus = companion != null, error = null)
        resetIdle()
        pump()
        return voice != null
    }

    private val hidLinkTimeout = Runnable {
        if (universal && useClassic && !handshake.ready) reconnect("电脑辅助连接超时")
    }
    private val hidLinkRetry = Runnable { tryHidLink() }

    // 加速只探测本次 HID 已配对且已连接的电脑。电视、遥控面板和明确选用蓝牙时不探测。
    private fun tryHidLink() {
        if (!universal || !foreground || state.switching || state.remotePanel || !state.connected ||
            state.link == LinkPreference.BLUETOOTH || useClassic || voice != null) return
        val peer = hid?.companionPeer() ?: return
        val eligible = peer.address == preferences.getString("lastMac", null) || safely(false) {
            peer.uuids?.any { it.uuid.toString().equals(ClassicWire.SERVICE_UUID, true) } == true ||
                peer.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER
        }
        if (eligible) openHidLink(peer)
    }

    private fun openHidLink(peer: BluetoothDevice) {
        handler.removeCallbacks(hidLinkRetry)
        classicPeer = peer
        connectingAt = SystemClock.elapsedRealtime()
        classic.connect(peer)
        handler.postDelayed(hidLinkTimeout, InputTuning.DEDICATED_HANDSHAKE_MILLIS)
    }

    private fun closeHidLink() {
        stopOrientation()
        aim.disconnect()
        handler.removeCallbacks(hidLinkRetry)
        handler.removeCallbacks(hidLinkTimeout)
        handler.removeCallbacks(wifiRetry)
        handler.removeCallbacks(heartbeat)
        if (state.hidAccelerated) resetMotion()
        classic.close()
        classicPeer = null
        state = state.copy(windowsHost = false)
        handshake.reset()
        flight = null
        events.reset()
        state = state.copy(hidAccelerated = false, hidPermission = HidPermission.UNKNOWN,
            cable = CableState.IDLE, wifi = WifiState.IDLE, wifiCapable = false, extendedInput = false)
    }

    // HID 留作热备。触摸或拖拽进行中不接管；失去许可或链路时立即松开并清掉在途位移。
    private fun updateHidRoute() {
        if (!universal || !handshake.ready || !foreground || state.switching || state.remotePanel) return
        val fast = state.wifi == WifiState.ACTIVE || state.cable == CableState.ACTIVE
        val busy = touchGestures != null || state.pressed.isNotEmpty() || state.calibrating || voice != null
        val accelerated = state.hidPermission.routeToMac(state.hidAccelerated, fast, busy)
        if (accelerated == state.hidAccelerated) return
        if (!accelerated) { stopOrientation(); aim.stop() }
        if (voice == null) {
            resetMotion()
            hid?.releaseAll()
            events.safetyStop(if (accelerated && state.running) ControlCommand.RESUME else ControlCommand.PAUSE)
        }
        state = state.copy(hidAccelerated = accelerated)
        if (accelerated && aim.displays.isNotEmpty()) {
            aim.refresh()
            restoreAimOnConnection()
        }
        Log.i(TAG, "event=hid-route accelerated=$accelerated usb=" + state.cable + " wifi=" + state.wifi)
        pump()
    }

    private fun resetIdle() {
        handler.removeCallbacks(voiceIdle)
        if (state.inputProblem == null || state.listening) handler.postDelayed(voiceIdle, InputTuning.VOICE_IDLE_MILLIS)
    }

    // 封存旧来源，再接受新来源从空串开始的快照。按键、输入法、独立听写共用同一条可靠链路。
    private fun separateInput(): Boolean {
        if (voice?.separate() != true) return false
        sealLocalDraft()
        pump()
        return voice != null
    }

    private fun sealLocalDraft() {
        handler.removeCallbacks(voiceSeal)
        clearVoiceEditor?.invoke()
        state = state.copy(draft = state.draft.seal())
    }

    fun toggleKeyboard() {
        if (state.dictating || !ensureVoice()) return
        if (state.voiceMode == VoiceMode.KEYBOARD) {
            state = state.copy(voiceMode = VoiceMode.EDIT)
        } else {
            if (!separateInput()) return
            state = state.copy(voiceMode = VoiceMode.KEYBOARD)
        }
        resetIdle()
    }

    fun keyboardHidden() {
        if (state.voiceMode == VoiceMode.KEYBOARD && !state.voiceFinishing) {
            state = state.copy(voiceMode = VoiceMode.EDIT)
            resetIdle()
        }
    }

    fun startDictation(): Boolean {
        if (state.dictating) return false
        fromPad = voice == null
        if (!ensureVoice() || !separateInput()) return false
        moveRemaining = 0
        afterDictation = null
        level = 0f
        state = state.copy(voiceMode = VoiceMode.HOLD, speechStart = SystemClock.elapsedRealtime(), error = null)
        resetIdle()
        speech.start(
            onLevel = { level = it },
            onWords = ::dictationWords,
            onDone = { error -> if (state.dictating) dictationDone(error) }
        )
        return true
    }

    private fun dictationWords(text: String) {
        if (!state.dictating) return
        // 收尾解码偶尔返回空串。保留最后一份预览供核对，不把空结果当作用户取消。
        if ((state.windowsInput || state.inputProblem != null) && text.isEmpty() && state.draft.live.isNotEmpty()) {
            pauseWindowsInput("收尾时没有识别到文字。已保留刚才的预览，请核对后写入。")
            return
        }
        changeText(text, fromSpeech = true)
    }

    fun lockDictation() {
        if (state.voiceMode == VoiceMode.HOLD) state = state.copy(voiceMode = VoiceMode.LOCKED)
    }

    fun stopDictation() {
        if (!state.listening) return
        state = state.copy(voiceMode = VoiceMode.DRAIN)
        handler.removeCallbacks(voiceIdle)
        speech.stop()
    }

    fun cancelDictation() {
        if (!state.dictating) return
        speech.cancel()
        afterDictation = null
        // 只回退本轮未封存的识别文字。绝不模拟连续退格去猜 Mac 的内容。
        changeText("", fromSpeech = true)
        if (voice == null) return
        state = state.copy(voiceMode = VoiceMode.EDIT)
        if (fromPad) finishVoice() else resetIdle()
    }

    private fun dictationDone(error: String?) {
        val empty = state.draft.live.isEmpty()
        val message = error ?: if (empty) "没有听清，请靠近麦克风再试" else null
        state = state.copy(voiceMode = VoiceMode.EDIT, error = message)
        val edit = afterDictation
        afterDictation = null
        // 自绘聊天框不一定能读取旧文字。最后一次识别结束即通知它写入，
        // 预览页继续保留，只有用户点「发送」才会发 Enter。
        if (state.inputProblem != null) return
        if (state.windowsInput && error != null && !empty) {
            pauseWindowsInput(error)
            return
        }
        if (!empty && edit == null && state.preview && error == null) {
            if (state.windowsInput) voice?.confirmWhenDrained()
            else if (voice?.commitForMacChat() == true) sealLocalDraft()
            pump()
        }
        resetIdle()
        when {
            edit != null -> edit()
            !state.preview || (empty && fromPad) -> finishVoice()
        }
    }

    fun keyboardCommitted() {
        if (state.voiceMode != VoiceMode.KEYBOARD || state.voiceFinishing || state.inputProblem != null) return
        if (!state.windowsInput) {
            val sync = voice ?: return
            if (sync.commitForMacChat()) sealLocalDraft()
            if (sync.macChat) pump()
            return
        }
        // 等输入法本次事务结束。若紧接着开始新的组字，changeText 会撤销这个定时任务。
        handler.removeCallbacks(voiceSeal)
        handler.postDelayed(voiceSeal, 100L)
    }

    fun voiceTextChanged(text: String) {
        if (state.voiceMode == VoiceMode.KEYBOARD) changeText(text, fromSpeech = false)
    }

    private fun changeText(text: String, fromSpeech: Boolean) {
        val sync = voice ?: return
        if (state.voiceFinishing) return
        val plain = text.map { if (it.isISOControl() || it == '\u2028' || it == '\u2029') ' ' else it }.joinToString("")
        if (plain.toByteArray().size > VoiceWire.MAX_TEXT_BYTES) {
            if (fromSpeech) {
                speech.cancel()
                dictationDone("本段已满，按住可继续听写")
            } else {
                state = state.copy(error = "本段文字过长，已保留上次输入，请分段输入")
                separateInput()
            }
            return
        }
        if (!sync.update(plain, defer = state.windowsInput || sync.macChat || state.inputProblem != null)) return
        state = state.copy(draft = state.draft.replace(plain), error = null)
        handler.removeCallbacks(voiceSeal)
        if (!fromSpeech && !sync.macChat && state.inputProblem == null) handler.postDelayed(voiceSeal, InputTuning.VOICE_CONFIRM_MILLIS)
        resetIdle()
        pump()
    }

    fun undoVoice() {
        if (!state.draft.canUndo || state.dictating || state.voiceFinishing || state.inputProblem != null) return
        val next = state.draft.undo()
        clearVoiceEditor?.invoke()
        changeText(next.live, fromSpeech = false)
        // 恢复的文字没有 IME 组字区，下一次键入必须从独立片段开始。
        if (next.live.isNotEmpty()) separateInput()
    }

    fun repeatVoiceKey(op: Int, heldMillis: Long) {
        if (nativeBackspace(op)) return
        if (!state.dictating && flight == null && voice?.canRepeatKey == true) {
            moveRemaining = 0
            queueVoiceKey(op, if (state.extendedInput) VoiceWire.repeatCount(heldMillis) else 1)
        }
    }

    private fun nativeBackspace(op:Int):Boolean {
        if (op!=VoiceWire.BACKSPACE || !state.nativeHid || state.voiceSupported) return false
        if (canUseButtons) remotePulse(RemoteKey.BACKSPACE)
        return true
    }

    fun voiceKey(op: Int) {
        if (nativeBackspace(op)) return
        if (op == VoiceWire.SELECT_ALL && (!state.extendedInput || state.waitingForFocus)) return
        if (state.dictating) {
            if (state.voiceMode == VoiceMode.LOCKED) {
                afterDictation = { voiceKey(op) }
                stopDictation()
            }
            return
        }
        moveRemaining = 0
        if (ensureVoice()) queueVoiceKey(op)
    }

    private fun queueVoiceKey(op: Int, count: Int = 1) {
        val sync = voice ?: return
        if (!sync.pressKey(op, count)) return
        handler.removeCallbacks(voiceSeal)
        resetIdle()
        clearVoiceEditor?.invoke()
        state = state.copy(draft = state.draft.key(op, count), error = null)
        pump()
    }

    // 大跨度点击和跳至末尾逐条等确认。新的手势随时可以取代未发的移动。
    fun seekVoice(offset: Int) {
        if (state.dictating || state.voiceFinishing || voice == null || state.inputProblem != null) return
        moveRemaining = state.draft.distanceTo(offset)
        advanceSeek()
    }

    private fun advanceSeek() {
        if (moveRemaining == 0 || voice?.canRepeatKey != true) return
        val right = moveRemaining > 0
        val steps = kotlin.math.abs(moveRemaining).coerceAtMost(if (state.extendedInput) VoiceWire.MAX_REPEAT else 1)
        moveRemaining += if (right) -steps else steps
        queueVoiceKey(if (right) VoiceWire.RIGHT else VoiceWire.LEFT, steps)
    }

    fun finishVoice() {
        if (state.inputProblem != null) leaveVoice(null) else closeInput(send = false)
    }

    // 仅编辑页的「发送」按钮可请求回车。超时、收起键盘、停止听写都不能触发。
    fun sendVoice() {
        if (!state.extendedInput || state.dictating || state.waitingForFocus || state.voiceFinishing || state.inputProblem != null) return
        closeInput(send = true)
    }

    private fun closeInput(send: Boolean) {
        val sync = voice ?: return
        if (state.voiceFinishing) return
        if (state.dictating) {
            afterDictation = ::finishVoice
            stopDictation()
            return
        }
        moveRemaining = 0
        state = state.copy(voiceFinishing = true, voiceSending = send)
        handler.removeCallbacks(voiceSeal)
        handler.removeCallbacks(voiceIdle)
        sync.finishWhenDrained(send)
        pump()
    }

    private fun clearVoice(error: String? = null) {
        handler.removeCallbacks(voiceSeal)
        handler.removeCallbacks(voiceIdle)
        resumeAfterVoice = false
        moveRemaining = 0
        afterDictation = null
        speech.cancel()
        if (voice == null) return
        voice = null
        state = state.copy(voiceMode = VoiceMode.CLOSED, draft = VoiceDraft(), voiceFinishing = false, voiceSending = false, waitingForFocus = false,
            voiceCharacters = 0, inputProblem = null, error = error ?: state.error)
    }

    private fun voiceSubmitted(message: EventMessage.Voice) {
        if (voice?.submitted(message) == VoiceSync.Effect.CLEAR_EDITOR) sealLocalDraft()
    }

    private fun voiceAcknowledged(message: EventMessage.Voice) {
        val sync = voice ?: return
        if (sync.acknowledge(message) == VoiceSync.Effect.CLOSED) {
            leaveVoice(state.error)
        } else {
            state = state.copy(voiceCharacters = sync.acknowledgedCharacters, waitingForFocus = false)
            advanceSeek()
        }
    }

    private fun leaveVoice(notice: String?) {
        if (voice == null) return
        val resume = resumeAfterVoice && foreground && !closing && state.connected && !state.switching
        clearVoice(notice)
        if (universal && useClassic && (state.link == LinkPreference.BLUETOOTH || state.hidPermission == HidPermission.UNKNOWN)) closeHidLink()
        if (resume) {
            toggleMotion()
            if (notice != null && state.error == null) state = state.copy(error = notice)
        }
    }

    // Windows 的投递失败不能结束手机上的听写。留在当前页面，允许识别器交付尾句。
    private fun pauseWindowsInput(reason: String) {
        val sync = voice ?: return
        sync.pauseDelivery()
        handler.removeCallbacks(voiceSeal)
        if (!state.listening) handler.removeCallbacks(voiceIdle)
        moveRemaining = 0
        afterDictation = null
        state = state.copy(inputProblem = reason, waitingForFocus = false, voiceFinishing = false,
            voiceSending = false, error = null)
    }

    val hasRetryText get() = voice?.retryText?.isNotEmpty() == true
    val canRetryInput get() = foreground && !closing && !state.switching && state.connected &&
        state.windowsInput && state.voiceSupported && state.inputProblem != null && !state.dictating &&
        voice?.canRetry == true && flight?.event?.message !is EventMessage.Voice

    // 手动重试需要重新确认电脑焦点。仅提交本次未确认的文字，不重放按键或回车。
    fun retryInput() {
        if (!canRetryInput) return
        val text = voice?.retryText ?: return
        val fresh = VoiceSync(ClassicWire.MAX_LENGTH - 1)
        fresh.update(text, defer = true)
        fresh.confirmWhenDrained()
        voice = fresh
        clearVoiceEditor?.invoke()
        state = state.copy(voiceMode = VoiceMode.EDIT, draft = VoiceDraft(live = text),
            voiceCharacters = 0, waitingForFocus = true, inputProblem = null, error = null)
        resetIdle()
        pump()
    }

    private fun voiceRejected(status: Int = 2) {
        if (!state.windowsInput) {
            leaveVoice(VoiceWire.rejectionHint(status, false))
            return
        }
        Log.i(TAG, "event=windows-input-paused status=$status mode=" + state.voiceMode)
        pauseWindowsInput(when (status) {
            3 -> "未找到输入框。请开启电脑端「聊天兼容」，再点回聊天框。"
            8, 9 -> "电脑未确认写入。请先核对聊天框，缺字时再重新写入。"
            else -> VoiceWire.rejectionHint(status, true) ?: "请重新点选电脑输入框。"
        })
    }

    private fun waitForFocus() {
        val pending = voice ?: return
        state = state.copy(waitingForFocus = true)
        // 保持心跳畅通，不占用蓝牙写入槽；退出或断开后不唤醒旧会话。
        handler.postDelayed({
            if (voice === pending && state.inputProblem == null) {
                if (!pending.checkFocusAgain()) voiceRejected(3)
                pump()
            }
        }, 160L)
    }

    fun requiredPermissions(): Array<String> = if(universal && hid!=null)hid.permissions() else if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    fun hasPermissions() = requiredPermissions().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    fun bluetoothEnabled() = hasPermissions() && safely(false) { adapter?.isEnabled == true }
    fun permissionsChanged() { if(universal)hid?.permissionsChanged() else if (foreground) beginSearch() }
    private val wifiRetry = Runnable { tryWifi() }
    private var wifiCooldownUntil = 0L

    fun setLink(value: LinkPreference) {
        if (voice != null || closing || state.switching || value == state.link || (!universal && !useClassic)) return
        preferences.edit { putString("link", value.name) }
        if (universal) {
            closeHidLink()
            wifiCooldownUntil = 0L
            state = state.copy(link = value, error = null)
            tryHidLink()
            return
        }
        state = state.copy(link = value, status = "正在切换连接…", error = null)
        // 原会话关闭会让接收端释放按键，下一次握手使用新密钥和序号。
        wifiCooldownUntil = 0L
        closeGatt()
        reconnectCooldown.reset()
        beginSearch()
    }

    fun tryWifi() {
        if (state.direct || !foreground || !state.connected || !useClassic || !handshake.ready || !state.wifiCapable ||
            !state.link.usesWifi(state.cable == CableState.ACTIVE) || state.cable == CableState.CONNECTING ||
            state.switching || closing || state.wifi == WifiState.CONNECTING || state.wifi == WifiState.ACTIVE) return
        handler.removeCallbacks(wifiRetry)
        val remaining = wifiCooldownUntil - SystemClock.elapsedRealtime()
        if (remaining > 0) { handler.postDelayed(wifiRetry, remaining); return }
        state = state.copy(wifi = WifiState.CONNECTING)
        classic.tryWifi { ready ->
            val wasActive = state.wifi == WifiState.ACTIVE
            state = state.copy(wifi = if (ready) WifiState.ACTIVE else WifiState.UNAVAILABLE)
            updateHidRoute()
            if (!ready && foreground && !closing) {
                if (wasActive) {
                    wifiCooldownUntil = SystemClock.elapsedRealtime() + 12_000L
                    val waiting = flight?.event
                    if (waiting?.requiresResponse == true && waiting.message !is EventMessage.Voice) {
                        val command = (waiting.message as? EventMessage.Control)?.command
                        if (command == ControlCommand.HEARTBEAT_ACTIVE || command == ControlCommand.HEARTBEAT_PAUSED) {
                            flight = null
                            pump()
                        } else {
                            reconnect("Wi-Fi 已断开，正在恢复蓝牙")
                            return@tryWifi
                        }
                    }
                }
                handler.postDelayed(wifiRetry, 15_000L)
            }
        }
    }

    fun tryCable() {
        if (state.link != LinkPreference.AUTO || !foreground || !state.connected || !state.extendedInput || !useClassic || !handshake.ready ||
            (universal && state.hidPermission == HidPermission.UNKNOWN) ||
            state.switching || closing || state.cable == CableState.CONNECTING || state.cable == CableState.ACTIVE) return
        state = state.copy(cable = CableState.CONNECTING)
        classic.tryCable { ready ->
            state = state.copy(cable = if (ready) CableState.ACTIVE else CableState.UNAVAILABLE)
            updateHidRoute()
            if (!ready) tryWifi() else {
                handler.removeCallbacks(wifiRetry)
                // 等 Wi-Fi 最后一个可靠操作确认，再关 UDP。
                fun retireWifi() {
                    if (state.cable != CableState.ACTIVE || state.wifi == WifiState.IDLE) return
                    if (flight?.event?.requiresResponse == true) handler.postDelayed({ retireWifi() }, 25)
                    else { classic.stopWifi(); state = state.copy(wifi = WifiState.IDLE) }
                }
                retireWifi()
            }
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!foreground || state.switching) return
            if (intent.action == Intent.ACTION_POWER_CONNECTED) {
                handler.postDelayed({ tryCable() }, 1200L)
                return
            }
            if (universal || state.direct) return
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) == BluetoothAdapter.STATE_ON) beginSearch()
            else if (!bluetoothEnabled()) {
                stopSensors(); stopScan(); closeGatt(); state = state.copy(status = "请开启蓝牙", connected = false)
            }
        }
    }
    init { ContextCompat.registerReceiver(this.context, bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(Intent.ACTION_POWER_CONNECTED) }, ContextCompat.RECEIVER_EXPORTED) }

    // 在系统撤销前台HID通道之前尽早松键；onStop仍负责断开和注销。
    fun pauseBeforeBackground() {
        clearVoice()
        resumeAfterHidRecovery=false
        stopSensors()
        if (universal) hid?.releaseAll()
        if (!state.nativeHid && state.connected && state.eventsSupported) {events.safetyStop(ControlCommand.PAUSE);pump()}
    }
    fun setForeground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        if (active) {
            if (closing) closeGatt()
            statsStartedAt = SystemClock.elapsedRealtime()
            handler.postDelayed(stats, InputTuning.STATUS_INTERVAL_MILLIS)
            if(universal)hid?.activate(true) else {handler.postDelayed(heartbeat, InputTuning.HEARTBEAT_MILLIS);beginSearch()}
        } else {
            clearVoice()
            resumeAfterHidRecovery=false
            stopSensors(); stopScan()
            handler.removeCallbacks(retry); handler.removeCallbacks(stats); handler.removeCallbacks(heartbeat)
            searchStartedAt = null
            if(universal){closeHidLink();hid?.setForeground(false)}
            else if (state.eventsSupported && (gatt != null || useClassic)) {
                // 先完成可靠的 DISCONNECT 再关链路；已断网时由 Mac 的租约超时兜底。
                closing = true
                events.safetyStop(ControlCommand.DISCONNECT)
                pump()
                handler.postDelayed(closeAfterSafety, InputTuning.BACKGROUND_RELEASE_MILLIS)
            } else closeGatt()
            state = state.copy(status = "已暂停，返回前台后重新连接")
        }
    }
    fun close() { setForeground(false);speech.close();handler.removeCallbacksAndMessages(null);classic.destroy();if(Build.VERSION.SDK_INT>=28)hid?.close();context.unregisterReceiver(bluetoothReceiver) }
    private val closeAfterSafety = Runnable { if (closing) closeGatt() }

    fun toggleMotion(restoreAim:Boolean=true) {
        if (voice != null) return
        if (state.running) {
            if (aiming) aim.markPaused(true)
            stopSensors()
            resumeAfterHidRecovery=false
            if (universal) hid?.releaseAll()
            if (!state.nativeHid && state.eventsSupported) events.safetyStop(ControlCommand.PAUSE)
            pump(); return
        }
        if (!foreground || !state.connected) { if(universal)hid?.retry() else {reconnectCooldown.reset();beginSearch()}; return }
        resetMotion()
        if (state.inputMode == InputMode.GYROSCOPE && !state.remotePanel) {
            if (gyro == null || gravitySensor == null) { state = state.copy(error = "手机缺少陀螺仪或重力传感器。"); return }
            val gravityReady = sensors.registerListener(this, gravitySensor, InputTuning.SENSOR_PERIOD_MICROS, handler)
            stream.singleSample = universal || useClassic
            val period = if (stream.singleSample) InputTuning.FAST_SENSOR_PERIOD_MICROS else InputTuning.SENSOR_PERIOD_MICROS
            val gyroReady = sensors.registerListener(this, gyro, period, handler)
            if (!gravityReady || !gyroReady) { sensors.unregisterListener(this); state = state.copy(error = "运动传感器注册失败。"); return }
        }
        state = state.copy(running = true, error = null)
        if (!state.nativeHid && state.eventsSupported) queue(EventMessage.Control(ControlCommand.RESUME))
        if (aiming && restoreAim) useScreen()
        Log.i(TAG, "event=motion-start")
    }
    fun setInputMode(mode: InputMode) {
        if (mode == state.inputMode) return
        val resume = state.running
        stopSensors()
        if (universal) hid?.releaseAll()
        if (!state.nativeHid && !handshake.waiting) {
            if (state.connected && state.eventsSupported) events.safetyStop(ControlCommand.RELEASE_ALL) else events.reset()
        }
        state = state.copy(inputMode = mode)
        preferences.edit().putString("inputMode", mode.name).apply()
        pump()
        if (resume) toggleMotion()
        Log.i(TAG, "event=input-mode mode=$mode running=${state.running}")
    }
    private val finishTimedCalibration = Runnable { finishCalibration() }

    private val canChangeAim get() = foreground && supportsAim && state.inputMode == InputMode.GYROSCOPE &&
        !state.calibrating && !aim.calibrating && state.pressed.isEmpty() && voice == null && !closing && !state.switching

    fun setAimMode(enabled: Boolean) {
        if (!enabled && aim.calibrating) aim.cancel(resume=false)
        if (!canChangeAim || aim.enabled == enabled) return
        resetMotion()
        events.discardMovement()
        aim.activate(enabled)
        // 相对移动期间保持同一轮朝向基准。暂停、断开、后台或退出陀螺仪时统一释放。
        state=state.copy(error=null)
        if (state.running) queue(EventMessage.Control(ControlCommand.RELEASE_ALL))
        if (enabled) useScreen()
    }

    fun useScreen() {
        if (!canChangeAim || !aiming || aim.ready) return
        if (!state.running) { toggleMotion(); return }
        if (!startOrientation()) {
            state=state.copy(error="手机无法读取朝向，请切回相对移动")
            return
        }
        events.discardMovement()
        state=state.copy(error=null)
        aim.use()
    }

    fun selectScreen(display:AimDisplay) {
        if (!canChangeAim || !aiming || display==aim.selected) return
        if (aim.followsCursor) {
            // 由 Mac 移动并回报真实落点，手机只认回报，避免手选屏幕与系统光标分离。
            if (state.running) queue(EventMessage.Aim(AimFrame(display.id,AimStep.SELECT_SCREEN)))
            return
        }
        aim.select(display)
        if (state.running) useScreen()
    }

    private fun restoreAimOnConnection() {
        if (!canChangeAim || !aiming || aim.ready) return
        if (state.running || aim.autoResume) useScreen()
    }

    private fun cursorChanged(position:AimCursor) {
        if (!handshake.ready || !foreground || closing || state.switching || state.windowsInput || !aim.followsCursor) return
        position.metrics?.let { Log.i(TAG,"event=aim-metrics size=${it.width}x${it.height} sensitivity=${it.sensitivity} acceleration=${it.acceleration} speed=${aim.speed}") }
        if (aim.follow(position) && aiming && state.running) events.discardMovement()
    }

    // vivo 上重复注册已启用的传感器会返回 false。只在本轮首次校准时注册。
    private fun startOrientation(): Boolean {
        if (watchingOrientation) return true
        val sensor=orientation ?: return false
        watchingOrientation=sensors.registerListener(this,sensor,InputTuning.FAST_SENSOR_PERIOD_MICROS,handler)
        return watchingOrientation
    }

    private fun stopOrientation() {
        if (watchingOrientation) orientation?.let { sensors.unregisterListener(this,it) }
        watchingOrientation=false
    }

    fun calibrateScreen(five: Boolean) {
        if (!canChangeAim || !aiming) return
        if (!state.running) toggleMotion(restoreAim=false)
        if (!state.running) return
        if (!startOrientation()) {
            state=state.copy(error="手机无法读取朝向，请切回相对移动")
            return
        }
        resetMotion()
        events.discardMovement()
        // 首次启动时 RESUME 仍可能排队，必须保留它。
        queue(EventMessage.Control(ControlCommand.RELEASE_ALL))
        state=state.copy(error=null)
        aim.start(five)
    }

    fun beginCalibration(): Boolean {
        if (!canUseButtons || state.inputMode != InputMode.GYROSCOPE || state.remotePanel || state.pressed.isNotEmpty()) return false
        resetMotion()
        state = state.copy(calibrating = true)
        if (!state.nativeHid) {
            events.safetyStop(ControlCommand.RELEASE_ALL)
            pump()
        }
        Log.i(TAG, "event=calibration-start")
        return true
    }

    fun releaseCalibration(tapped: Boolean) {
        if (!state.calibrating) return
        if (!tapped) { finishCalibration(); return }
        state = state.copy(timedCalibration = true)
        handler.postDelayed(finishTimedCalibration, 1500L)
    }

    fun finishCalibration(cancelled: Boolean = false) {
        if (!state.calibrating) return
        val now = SystemClock.elapsedRealtimeNanos()
        val stable = !cancelled && calibration.finish(now)
        if (aiming) aim.clutchReleased()
        resetMotion()
        clickGuard.press(now)
        if (!cancelled) vibrator?.vibrate(VibrationEffect.createOneShot(InputTuning.HAPTIC_MILLIS, VibrationEffect.DEFAULT_AMPLITUDE))
        Log.i(TAG, "event=calibration-end stable=$stable cancelled=$cancelled")
    }

    private fun resetMotion() {
        volumeKeys.cancel()
        handler.removeCallbacks(finishTimedCalibration)
        calibration.resetWindow()
        if (universal) hid?.discardMovement()
        // 暂停/后台/断开已有控制消息负责 Mac 松键，同时取消手势计时，防止稍后补发按下。
        handler.removeCallbacks(longPressTimer); touchGestures = null
        generation++; stream.reset(); clickGuard.clear(); gravity = null
        ownership.clear(); state = state.copy(pressed = emptySet(), packetsPerSecond = 0, calibrating = false, timedCalibration = false)
        submitted = 0; samples = 0; statsStartedAt = SystemClock.elapsedRealtime()
    }
    private fun stopSensors() {
        sensors.unregisterListener(this)
        watchingOrientation=false
        aim.stop()
        resetMotion()
        state = state.copy(running = false)
    }

    fun press(button: PointerButton, token: String) {
        if (!canUseButtons) return
        if (ownership.press(button, token)) {
            generation++; stream.reset()
            if (universal) hid?.discardMovement()
            if (aiming) aim.guardClick() else if (!state.nativeHid) events.discardMovement()
            clickGuard.press(SystemClock.elapsedRealtimeNanos())
            queue(EventMessage.Button(button, ButtonPhase.DOWN))
            vibrator?.vibrate(VibrationEffect.createOneShot(InputTuning.HAPTIC_MILLIS, VibrationEffect.DEFAULT_AMPLITUDE))
        }
        state = state.copy(pressed = ownership.pressed)
    }
    fun release(button: PointerButton, token: String) {
        if (ownership.release(button, token) && state.eventsSupported && !closing) queue(EventMessage.Button(button, ButtonPhase.UP))
        state = state.copy(pressed = ownership.pressed)
    }
    fun accessibleClick(button: PointerButton) {
        press(button, "accessibility"); release(button, "accessibility")
    }
    fun scroll(vertical: Float, horizontal: Float, twoFinger: Boolean = false) {
        if (!canUseButtons) return
        if (universal && state.nativeHid) { hid?.scroll(vertical, horizontal); return }
        val factor = if (universal) hidSettings.scrollSpeed * (if (hidSettings.invertScroll) -1 else 1) else 1.0
        events.addScroll(vertical * factor, horizontal * factor, twoFinger && !universal)
        pump()
    }
    var centerCount by mutableIntStateOf(0)
        private set
    fun recenter() {
        if (state.nativeHid || !foreground || !state.connected || !state.eventsSupported || voice != null) return
        if (aiming) { calibrateScreen(false); return }
        centerCount++; resetMotion(); events.safetyStop(ControlCommand.RECENTER); pump()
    }
    fun setVolumeMode(mode: VolumeKeyMode) {
        if (mode == state.volumeMode) return
        volumeKeys.cancel()
        ownership.releasePrefix("volume:").forEach { queue(EventMessage.Button(it, ButtonPhase.UP)) }
        preferences.edit { putString("volumeMode", mode.name) }
        state = state.copy(volumeMode = mode, pressed = ownership.pressed)
    }
    fun volumeKey(keyCode: Int, down: Boolean, repeat: Int, time: Long): Boolean {
        val button = InputTuning.volumeButton(keyCode) ?: return false
        val mode = when {
            !canUseButtons -> VolumeKeyMode.PHONE
            state.volumeMode == VolumeKeyMode.COMPUTER && !supportsVolume -> VolumeKeyMode.PHONE
            else -> state.volumeMode
        }
        when (val action = volumeKeys.handle(keyCode, down, repeat, time, mode)) {
            VolumeKeys.Action.SYSTEM -> return false
            VolumeKeys.Action.CONSUMED -> Unit
            VolumeKeys.Action.MOUSE_DOWN -> press(button, "volume:$keyCode")
            VolumeKeys.Action.MOUSE_UP -> release(button, "volume:$keyCode")
            VolumeKeys.Action.LOUDER, VolumeKeys.Action.QUIETER -> {
                val up = action == VolumeKeys.Action.LOUDER
                if (volumeOnReceiver) {
                    if (repeat == 0 || events.canRepeatVolume()) {
                        queue(EventMessage.Control(if (up) ControlCommand.VOLUME_UP else ControlCommand.VOLUME_DOWN))
                    }
                } else if (universal) {
                    // HID 直接给当前主机发送一对媒体键，不额外振动或重复走加速链路。
                    val key = if (up) RemoteKey.VOLUME_UP else RemoteKey.VOLUME_DOWN
                    hid?.key(key, true)
                    hid?.key(key, false)
                }
            }
        }
        return true
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!foreground || !state.running || state.inputMode != InputMode.GYROSCOPE) return
        if (event.sensor == orientation) {
            if (aiming && !state.switching && !closing) {
                val a=event.values
                val w=if (a.size>=4) a[3].toDouble() else kotlin.math.sqrt((1.0-a[0]*a[0]-a[1]*a[1]-a[2]*a[2]).coerceAtLeast(0.0))
                val pose=AimPose.of(a[0].toDouble(),a[1].toDouble(),a[2].toDouble(),w) ?: return
                aim.sample(event.timestamp,pose,state.calibrating)
            }
            return
        }
        val v = Vector3(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
        if (event.sensor.type == Sensor.TYPE_GRAVITY) gravity = AndroidSensorAdapter.gravityToIOS(v)
        else if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            samples++
            if (!state.connected) { stream.reset(); clickGuard.clear(); return }
            val rate = AndroidSensorAdapter.gyroToIOS(v)
            if (state.calibrating) { calibration.observe(event.timestamp, rate); return }
            val g = gravity ?: return
            if (aiming) {
                val corrected=calibration.correct(rate)
                // 按真实角速度判断停手。指向速度在校准投影时独立应用，不受相对速度滑块影响。
                aim.rate(event.timestamp,corrected,g,if (universal) hidSettings else null)
                return
            }
            clickGuard.add(TimedMotion(event.timestamp, calibration.correct(rate), g))
            for (sample in clickGuard.ready(SystemClock.elapsedRealtimeNanos())) stream.add(AndroidSensorAdapter.seconds(sample.nanos), if (universal) sample.rotation else sample.rotation * state.speed.toDouble(), sample.gravity)
            pump()
        }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun queue(message: EventMessage) {
        if (!state.eventsSupported || (!state.connected&&!handshake.waiting)) return
        if (universal && state.nativeHid && message is EventMessage.Button) {
            hid?.button(message.button, message.phase == ButtonPhase.DOWN)
            return
        }
        if (!events.enqueue(message)) { reconnect("事件队列溢出，已清空旧输入"); return }
        pump()
    }
    private fun write(target: BluetoothGattCharacteristic, data: ByteArray, reliable: Boolean): Boolean {
        val connection = gatt ?: return false
        val type = if (reliable) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        return if (Build.VERSION.SDK_INT >= 33) connection.writeCharacteristic(target, data, type) == BluetoothStatusCodes.SUCCESS
        else {
            @Suppress("DEPRECATION")
            target.value = data
            target.writeType = type
            @Suppress("DEPRECATION")
            connection.writeCharacteristic(target)
        }
    }
    private fun pump() {
        if (universal) {
            if (useClassic && hid?.companionPeer() != classicPeer) {
                clearVoice("目标设备已变化")
                closeHidLink()
                return
            }
            if (foreground && state.running && state.connected && !state.calibrating) {
                stream.sendIfReady(true) { packet ->
                    if (state.nativeHid) hid?.motion(packet)
                    else hid?.mapMotion(packet, PointerButton.LEFT in state.pressed)?.let { events.addPointer(it.dx, it.dy) }
                    true
                }
            }
            if (!useClassic || (!handshake.waiting && !handshake.ready)) return
        }
        if ((!foreground && !closing) || (!state.connected&&!handshake.waiting)) return
        if (flight != null) {
            if (!handshake.waiting && SystemClock.elapsedRealtime() - flight!!.startedAt > InputTuning.WRITE_TIMEOUT_MILLIS) reconnect("写入回调超时")
            return
        }
        if(useClassic){pumpClassic();return}
        safely(false) {
            val event = eventCharacteristic?.let { events.next(SystemClock.elapsedRealtime()) { voice?.next() } }
            if (event != null) {
                val target = when {
                    event.message is EventMessage.Voice -> voiceCharacteristic
                    (event.message as? EventMessage.Control)?.command?.isVolume == true -> volumeCharacteristic
                    else -> eventCharacteristic
                } ?: return@safely false
                if (write(target, event.encoded(), event.requiresResponse)) {
                    events.committed(event)
                    if (event.message is EventMessage.Pointer) submitted++
                    flight = Flight(event = event, generation = generation, startedAt = SystemClock.elapsedRealtime())
                    val message = event.message
                    if (message is EventMessage.Voice) voiceSubmitted(message)
                    else Log.i(TAG, "event=send-event seq=${event.sequence} message=$message")
                    true
                } else { failedWrites++; false }
            } else if (foreground && state.running && !closing) {
                val target = motionCharacteristic ?: return@safely false
                stream.sendIfReady(true) { packet ->
                    val accepted = write(target, packet.encoded(), false)
                    if (accepted) { flight = Flight(motion = packet, generation = generation, startedAt = SystemClock.elapsedRealtime()); submitted++ }
                    else failedWrites++
                    accepted
                }
            } else false
        }
    }
    private fun classicConnected() {
        if(!foreground||state.switching||!useClassic)return
        classicVolume=false
        events.reset(when {
            !universal -> ClassicWire.WIFI_HELLO_SEQUENCE
            state.link == LinkPreference.BLUETOOTH -> ClassicWire.HELLO_SEQUENCE
            else -> ClassicWire.HID_HELLO_SEQUENCE
        })
        if (universal) {
            if (hid?.companionPeer() != classicPeer) { clearVoice(); closeHidLink(); return }
            handshake.begin(SystemClock.elapsedRealtime())
            events.safetyStop(ControlCommand.HELLO)
            pump()
            return
        }
        resetMotion();handshake.begin(SystemClock.elapsedRealtime())
        state=state.copy(status="正在完成专用连接，请稍候",connected=false,eventsSupported=true,error=null)
        queue(EventMessage.Control(ControlCommand.HELLO))
    }
    private fun pumpClassic() {
        val now=SystemClock.elapsedRealtime()
        val event=events.next(now) { voice?.next() }
        if(event!=null) {
            val f=Flight(event=event,generation=generation,startedAt=now)
            if(classic.write(ClassicFrame(ClassicWire.EVENT,event.encoded())){ok->classicWritten(f,ok)}) {
                events.committed(event);flight=f
                if(event.message is EventMessage.Pointer || (event.message as? EventMessage.Aim)?.frame?.step == AimStep.POINT) submitted++
                (event.message as? EventMessage.Voice)?.let(::voiceSubmitted)
            }
        }else if(!universal&&state.connected&&state.running&&!closing)stream.sendIfReady(true){packet->
            val f=Flight(motion=packet,generation=generation,startedAt=now)
            val accepted=classic.write(ClassicFrame(ClassicWire.MOTION,packet.encoded())){ok->classicWritten(f,ok)}
            if(accepted){flight=f;submitted++};accepted
        }
    }
    private fun classicWritten(f:Flight,ok:Boolean) {
        if(flight===f) {
            if(!ok){reconnect("专用串口写入失败，旧按键未重放");return}
            if(f.event?.requiresResponse!=true)flight=null
        }
        pump()
    }
    private fun classicAck(sequence:Int,status:Int) {
        // 显示器插拔通知不属于在途按键的回复。重新拉取完整列表后再切换。
        if (sequence==0 && status==AimFrame.DISPLAYS_CHANGED) {
            if (handshake.ready && foreground && !closing && !state.switching && !state.windowsInput) {
                if (aim.calibrating) aim.cancel()
                aim.refresh()
            }
            return
        }
        val f=flight?:return;val event=f.event?:return
        val screenFrame=(event.message as? EventMessage.Aim)?.frame
        if (status==AimFrame.PREVIEW_SUPPORTED && sequence==(event.sequence xor 0x8000) &&
            screenFrame!=null && (screenFrame.step==AimStep.CENTER || screenFrame.step==AimStep.TOP_LEFT)) {
            aim.allowPreview(screenFrame)
            return
        }
        if ((handshake.waiting && event.message==EventMessage.Control(ControlCommand.HELLO)) ||
            screenFrame?.step==AimStep.DISPLAYS) {
            if (handshake.waiting && status==AimFrame.CURSOR_SUPPORTED && sequence in 0x8000..0xffff) {
                aim.enableFollowing(sequence)
                return
            }
            AimDisplay.notice(sequence,status)?.let { aim.addDisplay(it); return }
        }
        if (!state.windowsInput && status == 0x44 && voice?.acceptChatHint(event, sequence, status) == true) {
            handler.removeCallbacks(voiceSeal)
            Log.i(TAG, "event=voice-mac-chat")
            return
        }
        if (handshake.waiting && ClassicWire.volumeMarker(event, sequence, status)) {
            classicVolume=true
            return
        }
        if (handshake.waiting && ClassicWire.windowsMarker(event, sequence, status)) {
            state = state.copy(windowsHost = true)
            return
        }
        if(!event.requiresResponse||event.sequence!=sequence)return
        if (screenFrame!=null && (status==0 || status==AimFrame.UNAVAILABLE)) {
            flight=null
            if (screenFrame.step==AimStep.DISPLAYS && status==0) {
                if (aim.updateDisplays(classicPeer?.address.orEmpty(),initial=false) && aiming) {
                    if (state.running) {
                        resetMotion()
                        events.discardMovement()
                        queue(EventMessage.Control(ControlCommand.RELEASE_ALL))
                    }
                    restoreAimOnConnection()
                }
            } else aim.acknowledge(screenFrame,status==0)
            pump()
            return
        }
        if (event.message is EventMessage.Voice && (status == VoiceWire.WAIT_FOCUS || VoiceWire.rejectionHint(status) != null)) {
            flight = null
            if (status == VoiceWire.WAIT_FOCUS) waitForFocus() else voiceRejected(status)
            pump()
            return
        }
        if (status == 0 && handshake.waiting &&
            (event.sequence == ClassicWire.WIFI_HELLO_SEQUENCE || event.sequence == ClassicWire.HID_HELLO_SEQUENCE) &&
            event.message == EventMessage.Control(ControlCommand.HELLO) && foreground && !closing && !state.switching) {
            // 上一版只识别 0x5753。第二次 HELLO 保留旧版的 USB 和编辑扩展。
            flight = null
            events.reset(ClassicWire.HELLO_SEQUENCE)
            queue(EventMessage.Control(ControlCommand.HELLO))
            return
        }
        val permission = if (universal) HidPermission.fromReply(event, status, state.hidPermission != HidPermission.UNKNOWN) else null
        val supportsWifi = handshake.waiting && (ClassicWire.supportsWifi(event, status) || permission != null)
        val extended = supportsWifi || (handshake.waiting && ClassicWire.supportsExtensions(event, status))
        if(status!=0 && !extended && permission == null){reconnect("电脑拒绝专用输入 $status，正在重新握手");return}
        flight=null
        if (permission != null) {
            state = state.copy(hidPermission = permission)
            updateHidRoute()
        }
        (event.message as? EventMessage.Voice)?.let(::voiceAcknowledged)
        if(event.message==EventMessage.Control(ControlCommand.HELLO)&&!closing&&!state.switching&&foreground&&handshake.acknowledge()) {
            if (!state.windowsInput && classicPeer!=null) aim.updateDisplays(classicPeer!!.address,initial=true)
            state = state.copy(extendedInput = extended, wifiCapable = supportsWifi && !state.direct)
            val elapsed=SystemClock.elapsedRealtime()-(searchStartedAt?:connectingAt);searchStartedAt=null
            if (universal) {
                handler.removeCallbacks(hidLinkTimeout)
                classic.record("hid-ready permission=" + state.hidPermission + " elapsedMs=$elapsed")
                if (permission == null && voice == null) { closeHidLink(); return }
                handler.removeCallbacks(heartbeat)
                handler.postDelayed(heartbeat, InputTuning.HEARTBEAT_MILLIS)
            } else {
                handler.removeCallbacks(retry)
                if (!state.windowsHost) classicPeer?.let{preferences.edit().putString("lastMac",it.address).apply()}
                reconnectCooldown.reset()
                val platform = if (state.windowsHost) "Windows" else "Mac"
                val channel = if (state.direct) "局域网" else "RFCOMM"
                state=state.copy(status="已连接 $platform · $channel · ${"%.1f".format(elapsed/1000.0)} 秒",connected=true,error=null,voiceSupported=true)
                prepareSpeech()
                classic.record("hello-ack paired=${classicPeer?.bondState==BluetoothDevice.BOND_BONDED} reconnectMs=$elapsed")
            }
            val plug = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val plugged = plug == BatteryManager.BATTERY_PLUGGED_USB || plug == BatteryManager.BATTERY_PLUGGED_AC
            if (state.link.usesUsb(plugged) && extended) tryCable() else tryWifi()
            if(state.running && !state.nativeHid)queue(EventMessage.Control(ControlCommand.RESUME))
            if (aim.displays.isNotEmpty() && !state.nativeHid) {
                aim.refresh()
                restoreAimOnConnection()
            }
        }
        if(closing&&event.message==EventMessage.Control(ControlCommand.DISCONNECT))closeGatt() else pump()
    }
    private val heartbeat = object : Runnable {
        override fun run() {
            if (!foreground) return
            if (universal) {
                if (!useClassic || !handshake.ready) return
                updateHidRoute()
                events.enqueue(EventMessage.Control(if (state.hidAccelerated && state.running) ControlCommand.HEARTBEAT_ACTIVE else ControlCommand.HEARTBEAT_PAUSED))
                pump()
                if (universal && useClassic) handler.postDelayed(this, InputTuning.HEARTBEAT_MILLIS)
                return
            }
            if (state.connected && state.eventsSupported) queue(EventMessage.Control(if (state.running) ControlCommand.HEARTBEAT_ACTIVE else ControlCommand.HEARTBEAT_PAUSED))
            handler.postDelayed(this, InputTuning.HEARTBEAT_MILLIS)
        }
    }
    private val stats = object : Runnable {
        override fun run() {
            if (!foreground) return
            val now = SystemClock.elapsedRealtime()
            val elapsed = (now - statsStartedAt).coerceAtLeast(1)
            val native = if (universal) hid?.submittedAndReset() ?: 0 else 0
            val sent = if (state.nativeHid) native else submitted
            val rate = (sent * 1_000.0 / elapsed).roundToInt()
            state = state.copy(packetsPerSecond = rate)
            Log.i(TAG, "hz=$rate samples=$samples submitted=$sent writeErrors=$failedWrites connected=${state.connected} running=${state.running} mode=${state.inputMode} transport=${state.method} usb=${state.cable} wifi=${state.wifi}")
            statsStartedAt = now; submitted = 0; samples = 0; failedWrites = 0
            if (!handshake.waiting && flight != null && now - flight!!.startedAt > InputTuning.WRITE_TIMEOUT_MILLIS) reconnect("写入回调超时")
            pump()
            handler.postDelayed(this, InputTuning.STATUS_INTERVAL_MILLIS)
        }
    }
    private val retry = object : Runnable {
        override fun run() {
            if (!foreground || universal || state.switching || state.connected) return
            if(useClassic) {
                val now=SystemClock.elapsedRealtime()
                val remaining=if(handshake.waiting)handshake.remainingMillis(now)else InputTuning.DEDICATED_HANDSHAKE_MILLIS-(now-connectingAt)
                if(remaining<=0)reconnect("专用连接超时，请确认电脑已打开接收端并授权本手机")
                else handler.postDelayed(this,minOf(remaining,InputTuning.RECONNECT_MILLIS))
                return
            }
            if (gatt != null && SystemClock.elapsedRealtime() - connectingAt >= InputTuning.RECONNECT_MILLIS) closeGatt()
            beginSearch()
        }
    }
    private fun beginSearch() {
        if (!foreground || universal || state.switching || closing) return
        val wait = reconnectCooldown.remainingMillis(SystemClock.elapsedRealtime())
        if (wait > 0) { handler.removeCallbacks(retry);handler.postDelayed(retry,wait);return }
        if (state.direct) {
            if (state.connected || networkOpen) return
            val pc=network.saved
            if (pc==null) state=state.copy(status="请选择局域网电脑")
            else startNetwork(pc,false)
            return
        }
        if (!hasPermissions()) { state = state.copy(status = "请允许蓝牙权限"); return }
        if (!bluetoothEnabled()) { state = state.copy(status = "请开启蓝牙"); return }
        if (state.connected) return
        if (searchStartedAt == null) searchStartedAt = SystemClock.elapsedRealtime()
        state = state.copy(status = "正在连接电脑", connected = false)
        safely(Unit) {
            if (gatt == null && !useClassic) {
                val selected = state.selectedComputer
                val paired = if (selected == null) emptySet() else adapter?.bondedDevices.orEmpty().map { it.address }.toSet()
                val scanned = candidate
                val address = ClassicWire.computerAddress(selected, paired, scanned?.address, preferences.getString("lastMac", null))
                candidate = null
                if (address != null && BluetoothAdapter.checkBluetoothAddress(address)) {
                    (scanned?.takeIf { it.address == address } ?: adapter?.getRemoteDevice(address))?.let(::connect)
                } else if (selected != null) {
                    state = state.copy(status = "请重新配对或切换电脑")
                }
            }
            if (state.selectedComputer == null && !useClassic && !scanning) adapter?.bluetoothLeScanner?.let {
                it.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(serviceID)).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
                scanning = true
            }
        }
        handler.removeCallbacks(retry); handler.postDelayed(retry, InputTuning.RECONNECT_MILLIS)
    }
    private fun connect(device: BluetoothDevice) {
        connectingAt=SystemClock.elapsedRealtime()
        if(device.bondState==BluetoothDevice.BOND_BONDED){stopScan();classicPeer=device;classic.connect(device)}
        else gatt=device.connectGatt(context,false,callback,BluetoothDevice.TRANSPORT_LE)
    }
    private fun stopScan() { if (scanning) safely(Unit) { adapter?.bluetoothLeScanner?.stopScan(scanCallback); Unit }; scanning = false }
    private fun closeGatt(keepDraft: Boolean = false) {
        stopOrientation()
        aim.disconnect()
        val activeVoice = voice != null
        if (!keepDraft) clearVoice(if (activeVoice) "语音连接已断开，未确认的输入不会重发。" else null)
        handler.removeCallbacks(closeAfterSafety)
        handler.removeCallbacks(wifiRetry)
        classic.close();classicPeer=null;networkOpen=false;handshake.reset()
        network.cancel()
        state = state.copy(windowsHost=false, networkPairing=false, comparison=null, phoneAddress=null)
        val previous = gatt
        gatt = null; motionCharacteristic = null; eventCharacteristic = null; voiceCharacteristic = null; volumeCharacteristic = null; flight = null; closing = false
        resetMotion(); events.reset(); state = state.copy(connected = false, eventsSupported = false, cable = CableState.IDLE, wifi = WifiState.IDLE, wifiCapable = false, extendedInput = false, voiceSupported = false)
        safely(Unit) { previous?.disconnect(); previous?.close(); Unit }
        val done=afterDedicatedClose;afterDedicatedClose=null;done?.invoke()
    }
    private fun reconnect(reason: String) {
        Log.i(TAG, "event=disconnect reason=$reason")
        if (universal) {
            val ready = handshake.ready
            val quickRetry = state.cable == CableState.ACTIVE || state.wifi == WifiState.ACTIVE
            closeHidLink()
            leaveVoice(if (ready) "文字连接已断开，请核对输入后继续。" else "请在电脑上打开接收端并授权本手机，鼠标仍可使用。")
            if (foreground && !state.switching && state.link != LinkPreference.BLUETOOTH)
                handler.postDelayed(hidLinkRetry, if (quickRetry) 450L else 15_000L)
            return
        }
        val pairing=state.networkPairing
        val preserve = foreground && !closing && !state.switching && voice != null &&
            (state.windowsInput || state.inputProblem != null) && (state.draft.text.isNotEmpty() || state.dictating || state.inputProblem != null)
        if (preserve) {
            pauseWindowsInput("连接中断，已保留草稿。重连后请先核对输入框，再决定是否重新写入。")
            if (state.listening) stopDictation()
        }
        closeGatt(keepDraft = preserve)
        if (state.direct && (pairing || network.saved==null)) {
            handler.removeCallbacks(retry)
            state=state.copy(status="请重新连接",error=reason)
            return
        }
        reconnectCooldown.failed(SystemClock.elapsedRealtime())
        state = state.copy(status="连接失败 · 稍后重试",error=reason)
        if(foreground && !universal && !state.switching) {
            val saved=network.saved
            if (state.direct && saved!=null && !saved.fromPc) {
                // DHCP 换地址后，只有证书指纹相同的电脑可以接续已授权的会话。
                network.scan { peers ->
                    val match=peers.firstOrNull { it.fingerprint==saved.fingerprint }
                    if (match!=null && saved==network.saved && state.direct && !networkOpen && foreground)
                        network.save(saved.copy(address=match.address))
                }
            }
            handler.removeCallbacks(retry);handler.postDelayed(retry,InputTuning.RECONNECT_MILLIS)
        }
    }
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = onMain {
            if (!foreground || universal || state.direct || useClassic || state.selectedComputer != null || state.switching || closing || state.connected) return@onMain
            candidate = result.device
            safely(Unit) { if (gatt?.device?.address != result.device.address && reconnectCooldown.remainingMillis(SystemClock.elapsedRealtime())==0L) { closeGatt(); connect(result.device) } }
        }
        override fun onScanFailed(errorCode: Int) = onMain { scanning = false; state = state.copy(error = "蓝牙扫描失败：$errorCode，请稍后重试。") }
    }
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(connection: BluetoothGatt, status: Int, newState: Int) = onMain {
            if (gatt !== connection || !foreground || closing || universal) return@onMain
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) safely(Unit) {
                connection.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if (!connection.discoverServices()) reconnect("无法启动服务发现")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) reconnect("gatt=$status state=$newState")
        }
        override fun onServicesDiscovered(connection: BluetoothGatt, status: Int) = onMain {
            if (gatt !== connection || !foreground || closing || universal) return@onMain
            Log.i(TAG,"event=services status=$status peer=${connection.device.address} table=${connection.services.joinToString { service -> "${service.uuid}[${service.characteristics.joinToString { "${it.uuid}:${it.properties}" }}]" }}")
            val service = connection.getService(serviceID)
            val target = service?.getCharacteristic(motionID)
            if (status != BluetoothGatt.GATT_SUCCESS || target == null || (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) == 0) { reconnect(if(status!=BluetoothGatt.GATT_SUCCESS)"服务发现失败：$status"else"未发现专用服务：重开 WatchMouse；仍失败请在手机蓝牙取消该 Mac 配对"); return@onMain }
            reconnectCooldown.reset()
            motionCharacteristic = target
            val event = service?.getCharacteristic(eventID)
            val flags = BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
            eventCharacteristic = event?.takeIf { (it.properties and flags) == flags }
            volumeCharacteristic = service?.getCharacteristic(UUID.fromString(WatchMouseBLE.VOLUME_CHARACTERISTIC_UUID))
                ?.takeIf { it.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 }
            voiceCharacteristic = service?.getCharacteristic(UUID.fromString(VoiceWire.CHARACTERISTIC_UUID))
                ?.takeIf { it.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 }
            stopScan(); handler.removeCallbacks(retry)
            safely(Unit) { preferences.edit().putString("lastMac", connection.device.address).apply() }
            val elapsed = SystemClock.elapsedRealtime() - (searchStartedAt ?: SystemClock.elapsedRealtime()); searchStartedAt = null
            resetMotion(); events.reset()
            state = state.copy(status = "已连接 Mac · ${"%.1f".format(elapsed/1_000.0)} 秒", connected = true, eventsSupported = eventCharacteristic != null, error = null, voiceSupported = voiceCharacteristic != null, extendedInput = voiceCharacteristic != null)
            if (state.voiceSupported) prepareSpeech()
            if (state.eventsSupported) {
                queue(EventMessage.Control(ControlCommand.HELLO))
                if (state.running) queue(EventMessage.Control(ControlCommand.RESUME))
            }
            Log.i(TAG, "event=connected reconnectMs=$elapsed events=${state.eventsSupported}")
        }
        override fun onServiceChanged(connection: BluetoothGatt) = onMain { if (gatt === connection) reconnect("Mac 服务已变化") }
        override fun onCharacteristicWrite(connection: BluetoothGatt, target: BluetoothGattCharacteristic, status: Int) = onMain {
            if (gatt !== connection) return@onMain
            val completed = flight ?: return@onMain
            flight = null
            val voiceMessage = completed.event?.message as? EventMessage.Voice
            if (voiceMessage != null) {
                if (status == BluetoothGatt.GATT_SUCCESS) voiceAcknowledged(voiceMessage)
                else if (status == BluetoothGatt.GATT_WRITE_NOT_PERMITTED) voiceRejected()
                else { reconnect("语音写入失败：$status，未重发"); return@onMain }
                pump(); return@onMain
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                if (completed.event?.requiresResponse == true) { reconnect("可靠事件失败 $status，未重放旧按键"); return@onMain }
                if (completed.generation == generation && state.running && !closing) {
                    completed.motion?.let(stream::restoreMotion)
                    completed.event?.let { if (!events.restoreUnreliable(it)) { reconnect("位移重试队列溢出，已清空旧输入"); return@onMain } }
                }
                failedWrites++
            }
            if (closing && completed.event?.message == EventMessage.Control(ControlCommand.DISCONNECT)) closeGatt()
            else pump()
        }
    }
    private fun onMain(action: () -> Unit) { handler.post { action() } }
    private fun <T> safely(fallback: T, action: () -> T): T = try { action() } catch (error: SecurityException) {
        clearVoice()
        stopSensors(); events.reset(); flight = null
        try { gatt?.close() } catch (_: SecurityException) { }
        gatt = null; motionCharacteristic = null; eventCharacteristic = null; voiceCharacteristic = null; volumeCharacteristic = null; closing = false
        state = state.copy(connected = false, eventsSupported = false, cable = CableState.IDLE, wifi = WifiState.IDLE, wifiCapable = false, extendedInput = false, voiceSupported = false, error = "蓝牙权限已失效，请重新授权。")
        Log.w(TAG, "Bluetooth permission lost", error); fallback
    } catch (error: IllegalStateException) { state = state.copy(error = "蓝牙暂不可用：${error.message}"); fallback }
    companion object { const val TAG = "AndroidMouse" }
}
