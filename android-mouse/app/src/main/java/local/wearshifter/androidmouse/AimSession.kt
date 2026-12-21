package local.wearshifter.androidmouse

import android.content.SharedPreferences
import android.os.Handler
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.core.content.edit
import local.wearshifter.core.*

/** 手机保留分主机、分屏幕、分指向方式的范围。绝对姿态和未确认的采样从不落盘。 */
internal class AimSession(
    private val prefs: SharedPreferences,
    private val handler: Handler,
    private val send: (AimFrame) -> Unit,
    private val point: (AimFrame) -> Unit,
    private val buzz: () -> Unit
) {
    private var host = ""
    private val advertised = linkedMapOf<Int,AimDisplay>()
    var displays by mutableStateOf(emptyList<AimDisplay>()); private set
    var selected by mutableStateOf<AimDisplay?>(null); private set
    var enabled by mutableStateOf(false); private set
    var mapping by mutableStateOf(AimMapping.UNIFORM); private set
    val uniform get()=mapping==AimMapping.UNIFORM
    val natural get()=mapping==AimMapping.NATURAL
    var scale by mutableFloatStateOf(1f); private set
    var saved by mutableStateOf<AimMap?>(null); private set
    var stability by mutableStateOf(AimStability.NORMAL); private set
    var remembered by mutableStateOf(emptySet<Int>()); private set
    var settling by mutableStateOf(false); private set
    val hasMemory get()=selected?.id in remembered
    val autoResume get()=enabled && layout.canResume(prefs.all,selected)
    var ready by mutableStateOf(false); private set
    var configuring by mutableStateOf(false); private set
    var followsCursor by mutableStateOf(false); private set
    private var cursorDisplay:Int?=null
    private var landing:AimPoint?=null
    var step by mutableIntStateOf(-1); private set
    var full by mutableStateOf(false); private set
    var progress by mutableIntStateOf(0); private set
    var preview by mutableStateOf<AimPoint?>(null); private set
    var manual by mutableStateOf(false); private set
    private var previewSupported = false
    var hint by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    val calibrating get() = step >= 0
    private val identity get()=AimProfile(host,requireNotNull(selected).id)
    private val key get()=identity.key
    private val profile get()=identity.rangeKey(natural)
    private val trackingKey get()=if (uniform) identity.uniformKey else profile
    private val layout get()=AimLayout(host,displays)
    // 仅在同一轮连续监听内复用原点。关闭传感器后只保留范围和习惯。
    private val live=mutableMapOf<String,AimTracker>()
    private var starting:AimStart?=null
    private var returnToControl=false
    private var capture: AimCapture? = null
    private var pending: AimFrame? = null
    private var tracker: AimTracker? = null
    private var latest: AimPose? = null
    private var lastSample = 0L
    private var blockedUntil = 0L
    private var previous: AimFrame? = null
    private var rateMapper=PhoneRateMapper()
    private var deadzone=HidTuning.defaultDeadzone
    var speed by mutableFloatStateOf(prefs.getFloat("aim.pointerSpeed",AimResponse.DEFAULT_SPEED.toFloat())
        .takeIf { it in .3f..1.8f } ?: AimResponse.DEFAULT_SPEED.toFloat()); private set
    private var response=AimResponse(null,deadzone,speed.toDouble())
    fun setPointerSpeed(value:Float) {
        if (!value.isFinite()) return
        speed=value.coerceIn(.3f,1.8f)
        prefs.edit { putFloat("aim.pointerSpeed",speed) }
        response=AimResponse(response.metrics,deadzone,speed.toDouble(),response.hid)
    }
    private var lastSent = 0L
    private val timeout = Runnable {
        if (calibrating) {
            cancel()
            notice="本次校准已超时，原范围已保留"
        }
    }

    fun addDisplay(display: AimDisplay) { advertised[display.id]=display }
    fun enableFollowing(id:Int) {
        followsCursor=true
        cursorDisplay=id
    }
    fun follow(cursor:AimCursor):Boolean {
        if (!followsCursor) return false
        deadzone=cursor.deadzone
        response=AimResponse(cursor.metrics,deadzone,speed.toDouble(),response.hid)
        if (calibrating) return false
        cursorDisplay=cursor.screen
        val screen=displays.find { it.id==cursor.screen } ?: return false
        if (screen==selected) return false
        val wasReady=ready
        val wasConfiguring=configuring
        val pose=latest
        leaveControl()
        selected=screen
        load()
        configuring=wasConfiguring
        if (wasReady) {
            use()
            landing=cursor.point
            if (pose!=null) land(pose)
        }
        return true
    }
    private fun land(pose:AimPose) {
        val position=landing ?: return
        val origin=AimOrigin.from(pose) ?: return
        val active=AimTracker(origin,saved ?: AimMap.comfort,scale.toDouble(),stability)
        active.reanchor(pose,position)
        tracker=active
        live[trackingKey]=active
        landing=null
        starting=null
        settling=false
        remember()
    }
    fun updateDisplays(peer: String, initial: Boolean): Boolean {
        val before=if (host==peer) displays else emptyList()
        host=peer
        displays=advertised.values.toList()
        advertised.clear()
        val display=displays.find { it.id==cursorDisplay } ?: layout.choose(prefs.all,before)
        val changed=initial || selected!=display
        if (changed) {
            if (initial) stop() else leaveControl()
            selected=display
            enabled=display!=null && prefs.getBoolean("aim.enabled.$host",false)
        }
        if (changed || before!=displays) load()
        return changed
    }
    fun disconnect() {
        stop()
        followsCursor=false
        cursorDisplay=null
        deadzone=HidTuning.defaultDeadzone
        response=AimResponse(null,deadzone,speed.toDouble())
        advertised.clear()
        displays=emptyList()
        remembered=emptySet()
        selected=null
        enabled=false
        host=""
    }
    fun refresh() {
        if (calibrating) return
        advertised.clear()
        send(AimFrame(0,AimStep.DISPLAYS,watchDisplays=true,watchCursor=followsCursor))
    }
    fun title(display: AimDisplay): String {
        val peers=displays.filter { it.builtIn==display.builtIn }
        val name=if(display.builtIn) "内置屏" else "外接屏"
        return if (peers.size>1) "$name ${peers.indexOf(display)+1}" else name
    }
    private fun load() {
        val values=prefs.all
        remembered=displays.filter { AimProfile(host,it.id).known(values) }.map { it.id }.toSet()
        saved=null
        if (selected==null) return
        val id=identity
        mapping=id.mapping(values)
        saved=id.map(values,natural)
        scale=if (natural) 1f else id.scale(values)
        stability=id.stability(values)
    }
    private fun remember() {
        val screen=selected ?: return
        prefs.edit {
            putInt(layout.preferredKey,screen.id)
            putInt(layout.key,screen.id)
            putBoolean("$profile.used",true)
            putBoolean("aim.paused.$host",false)
        }
        remembered=remembered+screen.id
    }
    fun markPaused(value:Boolean) {
        if (host.isNotEmpty()) prefs.edit { putBoolean("aim.paused.$host",value) }
    }
    fun select(display: AimDisplay) {
        if (display !in displays || display==selected || calibrating) return
        leaveControl()
        selected=display
        prefs.edit { putInt(layout.preferredKey,display.id); putInt(layout.key,display.id) }
        load()
    }
    fun activate(value: Boolean) {
        leaveControl()
        enabled=value
        prefs.edit { putBoolean("aim.enabled.$host",value) }
    }
    fun chooseMapping(value:AimMapping) {
        if (value==mapping || calibrating) return
        val editing=configuring
        leaveControl()
        configuring=editing
        prefs.edit {
            putBoolean(identity.uniformKey,value==AimMapping.UNIFORM)
            putBoolean(identity.modeKey,value==AimMapping.NATURAL)
        }
        load()
    }
    fun setRange(value: Float) {
        if (natural || calibrating || !value.isFinite()) return
        if (ready) leaveControl()
        scale=value.coerceIn(.65f,1.5f)
        prefs.edit { putFloat("$key.scale",scale) }
    }
    fun chooseStability(value:AimStability) {
        if (calibrating || selected==null) return
        stability=value
        prefs.edit { putString("$key.stability",value.name) }
    }

    /** 直接进入控制，不启动手动校准向导。首次切入或重连时在后台取本次握姿。 */
    fun use() {
        if (!enabled || selected==null || calibrating || ready) return
        if (natural && saved==null) chooseMapping(AimMapping.COMFORT)
        leaveControl()
        tracker=live[trackingKey]?.adjusted(scale.toDouble(),stability)
        tracker?.let { live[trackingKey]=it }
        if (tracker==null) starting=AimStart()
        settling=starting!=null
        ready=true
        if (!settling) remember()
    }

    fun settings() {
        leaveControl()
        configuring=true
        refresh()
    }

    fun start(five: Boolean) {
        if (!enabled || selected==null || calibrating) return
        val center = if (five) tracker?.calibratedCenter else null
        val previousControl=ready
        leaveControl()
        returnToControl=previousControl
        full=five || (natural && saved==null)
        capture=AimCapture(full,saved ?: AimMap.comfort,scale.toDouble(),center)
        showStep()
    }
    fun allowPreview(frame: AimFrame) {
        if (pending==frame) previewSupported=true
    }
    fun useCurrentCorner() {
        if (pending!=null || step !in 1..4) return
        capture?.useCurrentCorner()
        progress=0
        manual=true
        hint="保持当前方向，停稳半秒"
    }
    private fun showStep() {
        step=capture!!.step
        manual=false
        preview=capture?.preview
        previous=null
        val target=if (full) AimStep.entries[step+1] else AimStep.QUICK_CENTER
        val frame=AimFrame(selected!!.id,target,natural)
        progress=0
        hint="正在显示目标…"
        pending=frame
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout,45_000L)
        send(frame)
    }
    fun acknowledge(frame: AimFrame, ok: Boolean) {
        if (pending!=frame) return
        if (!ok) {
            stop()
            configuring=true
            notice="未找到目标屏或未开启光标控制，请刷新屏幕列表"
            return
        }
        pending=null
        hint=null
        capture?.restartSample()
    }
    fun back() {
        if (step<1 || pending!=null) return
        capture?.back()
        showStep()
    }
    fun cancel(resume:Boolean=true) {
        val screen=selected ?: return
        val goBack=resume && returnToControl
        leaveControl()
        configuring=resume && !goBack
        send(AimFrame(screen.id,AimStep.HIDE))
        if (goBack) use()
    }
    fun stop() {
        live.clear()
        rateMapper=PhoneRateMapper()
        leaveControl()
    }
    private fun leaveControl() {
        configuring=false
        landing=null
        handler.removeCallbacks(timeout)
        starting=null; settling=false; returnToControl=false
        step=-1; progress=0; pending=null; capture=null; tracker=null
        previewSupported=false; preview=null; manual=false
        latest=null; previous=null; lastSent=0L; lastSample=0L; blockedUntil=0L
        ready=false; hint=null; notice=null
    }
    fun guardClick() { blockedUntil=SystemClock.elapsedRealtimeNanos()+InputTuning.CLICK_GUARD_MILLIS*1_000_000 }
    fun clutchReleased() {
        val active=tracker ?: return
        val pose=latest
        if (pose==null || SystemClock.elapsedRealtimeNanos()-lastSample>150_000_000L || !active.reanchor(pose)) {
            stop()
            configuring=true
            notice="请重新对准中心"
        } else guardClick()
    }
    fun rate(time:Long,rotation:Vector3,gravity:Vector3,hid:HidSettings?=null) {
        val active=tracker ?: return
        val rates=rateMapper.rates(rotation,gravity) ?: return
        if (response.hid!=hid) response=AimResponse(response.metrics,deadzone,speed.toDouble(),hid)
        active.rate(time,rates,hid?.deadzone ?: deadzone)
    }
    fun sample(time: Long, pose: AimPose, clutched: Boolean) {
        if (!enabled || time<=lastSample) return
        latest=pose; lastSample=time
        if (clutched || pending!=null) return
        val screen=selected ?: return
        val wizard=capture
        if (wizard!=null) {
            wizard.observe(time,pose)
            progress=wizard.progress
            hint=wizard.hint
            val result=wizard.result
            if (result!=null) {
                val range=result.map ?: saved ?: AimMap.comfort
                if (result.map!=null) {
                    saved=range
                    scale=1f
                    prefs.edit {
                        putString(profile,range.encode())
                        if (!natural) putFloat("$key.scale",scale)
                    }
                }
                handler.removeCallbacks(timeout)
                tracker=AimTracker(result.origin,range,scale.toDouble(),stability)
                live[trackingKey]=tracker!!
                if (uniform && result.map!=null) {
                    // 四角保存在省力指向。单独保存其原点，避免切换后混用两套坐标。
                    live[profile]=AimTracker(result.origin,range,scale.toDouble(),stability)
                }
                remember()
                capture=null; step=-1; ready=true; progress=0; hint=null
                preview=null; manual=false; previous=null
                guardClick()
                send(AimFrame(screen.id,AimStep.HIDE))
                point(AimFrame.point(screen.id,AimPoint.CENTER))
                buzz()
            } else if (wizard.step!=step) {
                buzz()
                showStep()
            } else if (time-lastSent >= 14_000_000L || previous==null) {
                val cursor=wizard.preview ?: return
                preview=cursor
                if (previewSupported) {
                    val frame=AimFrame.preview(screen.id,cursor,step,progress)
                    if (frame!=previous || time-lastSent>=180_000_000L) {
                        previous=frame
                        lastSent=time
                        point(frame)
                    }
                }
            }
            return
        }
        if (landing!=null) {
            land(pose)
            if (landing!=null) return
        }
        starting?.let { start ->
            val origin=start.sample(time,pose) ?: return
            tracker=AimTracker(origin,saved ?: AimMap.comfort,scale.toDouble(),stability)
            live[trackingKey]=tracker!!
            starting=null
            settling=false
            remember()
        }
        val active=tracker ?: return
        if (time<=blockedUntil) return
        val position=active.update(time,pose,if (uniform) response else null)
        val edge=if (followsCursor) AimEdge.beyond(active.unbounded) else null
        val frame=AimFrame.point(screen.id,position).let { if (edge!=null) it.copy(edge=edge) else it }
        // 停稳后低频补发最后的位置，避免丢失最后一个无线包。
        if (frame!=previous || time-lastSent>=180_000_000L) {
            previous=frame
            lastSent=time
            point(frame)
        }
    }
}
