package local.wearshifter.androidmouse

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import local.wearshifter.core.*

internal data class HidPeer(val address:String,val name:String,val connected:Boolean)
internal enum class HidSetup { PERMISSION, BLUETOOTH, PREPARING, DISCOVERABLE, PAIR, CONFIRM, CONNECTING, COMPLETE }
internal data class HidState(val status:String="已暂停",val error:String?=null,val registered:Boolean=false,val connected:Boolean=false,
    val attempts:Int=0,val blocked:Boolean=false,val peers:List<HidPeer> = emptyList(),val target:String?=null,
    val setup:HidSetup=HidSetup.PERMISSION,val boot:Boolean=false,val discoverable:Boolean=false,val busy:Boolean=false)

/** 仅使用公开HID设备API，所有回调和恢复串行到主线程；无后台服务。 */
@RequiresApi(28)
@SuppressLint("MissingPermission")
internal class HidController(private val context:Context,private val changed:(HidState)->Unit) {
    private val adapter=context.getSystemService(BluetoothManager::class.java)?.adapter
    private val preferences=context.getSharedPreferences("android-mouse",Context.MODE_PRIVATE)
    private val handler=Handler(Looper.getMainLooper())
    private var proxy:BluetoothHidDevice?=null
    private var device:BluetoothDevice?=null
    private var target=preferences.getString("lastHidHost",null)?.let{safe<BluetoothDevice?>(null){adapter?.getRemoteDevice(it)}}
    private var ignoredAddress:String?=null
    private var foreground=false;private var enabled=false;private var cycle=false
    private var epoch=0;private var closing=false;private var closed:(()->Unit)?=null
    private var stage="";private var failureSince:Long?=null;private var led:Byte=0
    private var pairedNow=false;private var pairing=false
    private val budget=HidRecoveryBudget(HidTuning.MAX_RECOVERY_ATTEMPTS)
    private val reports=HidOutbox()
    var state by mutableStateOf(HidState());private set
    var settings by mutableStateOf(loadSettings());private set
    private val mapper=HidPointerMapper().also{settings.configure(it)}
    private val scrollMapper=HidScrollMapper()
    private var scrollX=0.0;private var scrollY=0.0
    private var submitted=0
    val setupCompleted get()=preferences.getBoolean("hidSetupComplete",false)
    private fun log(text:String){Log.i("AndroidHid",text)}
    fun permissions()=if(Build.VERSION.SDK_INT>=31)arrayOf(Manifest.permission.BLUETOOTH_CONNECT,Manifest.permission.BLUETOOTH_ADVERTISE) else emptyArray()
    fun hasPermissions()=permissions().all{ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED}
    private fun <T> safe(fallback:T,call:()->T):T=try{call()}catch(e:RuntimeException){log("event=api-error ${e.javaClass.simpleName}: ${e.message}");fallback}
    private fun publish(message:String=state.status,error:String?=state.error) {
        val allowed=hasPermissions();val on=allowed&&safe(false){adapter?.isEnabled==true}
        val peers=if(allowed)safe(emptyList()){adapter?.bondedDevices?.map{HidPeer(it.address,it.name?:"未命名设备",it.address==device?.address)}?.sortedBy{it.name}?:emptyList()} else emptyList()
        val discover=on&&safe(false){adapter?.scanMode==BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE}
        val setup=when { !allowed->HidSetup.PERMISSION;!on->HidSetup.BLUETOOTH;!state.registered->HidSetup.PREPARING
            state.connected->HidSetup.COMPLETE;pairing->HidSetup.CONFIRM;target!=null->HidSetup.CONNECTING
            discover||pairedNow->HidSetup.PAIR;else->HidSetup.DISCOVERABLE }
        state=state.copy(status=message,error=error,attempts=budget.attempts,blocked=budget.blocked,peers=peers,
            target=target?.address,setup=setup,discoverable=discover,busy=cycle||closing)
        changed(state)
    }
    private val receiver=object:BroadcastReceiver(){override fun onReceive(c:Context?,intent:Intent?){
        when(intent?.action){
            BluetoothAdapter.ACTION_STATE_CHANGED->{if(safe(false){adapter?.isEnabled==true}){budget.retry();ensure()}else{closeInternal(false,null);publish("已暂停 · 请开启蓝牙",null)}}
            BluetoothAdapter.ACTION_SCAN_MODE_CHANGED->publish()
            BluetoothDevice.ACTION_BOND_STATE_CHANGED->{
                @Suppress("DEPRECATION") val peer=intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                val bond=intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE,-1)
                pairing=bond==BluetoothDevice.BOND_BONDING
                if(bond==BluetoothDevice.BOND_BONDED){pairedNow=true;if(target==null && peer?.address!=ignoredAddress){target=peer;budget.retry();ensure()}}
                if(bond==BluetoothDevice.BOND_NONE && peer?.address==target?.address){target=null;preferences.edit().remove("lastHidHost").apply();releaseAll();safe(false){device?.let{proxy?.disconnect(it)}?:false};clearConnection()}
                log("event=bond state=$bond");publish()
            }
        }
    }}
    init{ContextCompat.registerReceiver(context,receiver,IntentFilter().apply{addAction(BluetoothAdapter.ACTION_STATE_CHANGED);addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED);addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)},ContextCompat.RECEIVER_EXPORTED)}
    // 只向当前已连上的 HID 主机建立加速和文字通道，不沿用上次专用连接的设备。
    fun companionPeer(): BluetoothDevice? = device?.takeIf {
        enabled && foreground && !cycle && !closing && state.connected &&
            it.address == target?.address && safe(false) { it.bondState == BluetoothDevice.BOND_BONDED }
    }
    fun activate(active:Boolean){enabled=true;foreground=active;publish("已暂停 · 正在准备通用鼠标",null);ensure()}
    fun setForeground(active:Boolean){foreground=active
        if(!active){handler.removeCallbacks(retry);cycle=false;closeInternal(false,null);publish("已暂停 · 返回前台后自动恢复",null)}
        else{publish("已暂停 · 正在检查连接",null);if(!closing)ensure()}
    }
    fun permissionsChanged(){publish();ensure()}
    fun retry(){budget.retry();publish("已暂停 · 正在重试",null);ensure()}
    fun select(address:String){
        if(!hasPermissions()||cycle||closing)return
        val peer=safe<BluetoothDevice?>(null){adapter?.bondedDevices?.firstOrNull{it.address==address}}?:return
        ignoredAddress=null;releaseAll();target=peer;budget.retry()
        if(device?.address!=address && device!=null){cycle=true;budget.begin();beginStage("disconnect");if(!safe(false){proxy?.disconnect(device!!)==true})fail("无法断开上一台设备")}
        else ensure()
        publish("已暂停 · 正在连接 ${peer.name?:"设备"}",null)
    }
    fun prepareForget(address:String){if(target?.address==address){ignoredAddress=address;target=null;preferences.edit().remove("lastHidHost").putBoolean("hidSetupComplete",false).apply();releaseAll();closeInternal(false,null)};publish("请在系统蓝牙页取消该设备配对",null)}
    private val retry=Runnable{ensure()}
    private val timeout=Runnable{if(closing)finishClose() else if(cycle)fail("${stageName()}超时")}
    private fun stageName()=when(stage){"proxy"->"获取HID接口";"register"->"注册HID设备";"disconnect"->"断开旧设备";else->"连接目标设备"}
    private fun beginStage(value:String){stage=value;handler.removeCallbacks(timeout);handler.postDelayed(timeout,HidTuning.OPERATION_TIMEOUT_MILLIS);publish("已暂停 · ${stageName()}（${budget.attempts}/3）",null)}
    private fun ensure(){
        if(!enabled||!foreground||closing||cycle)return
        if(budget.blocked){publish("恢复失败3次 · 点击重试",budget.reason);return}
        if(!hasPermissions()){publish("已暂停 · 请允许附近设备权限",null);return}
        if(!safe(false){adapter?.isEnabled==true}){publish("已暂停 · 请开启蓝牙",null);return}
        if(target!=null && safe(false){target?.bondState!=BluetoothDevice.BOND_BONDED}){target=null;preferences.edit().remove("lastHidHost").apply()}
        if(state.connected && device?.address==target?.address){budget.succeeded();publish("已连接 ${device?.name?:"设备"}",null);return}
        if(state.registered && target==null){budget.succeeded();publish("已注册 · 选择已配对设备或开始配对",null);return}
        if(!budget.begin())return
        cycle=true;step()
    }
    private fun step(){
        if(!enabled||!foreground||closing)return
        val token=epoch
        if(proxy==null){
            beginStage("proxy")
            val listener=object:BluetoothProfile.ServiceListener{
                override fun onServiceConnected(profile:Int,p:BluetoothProfile){handler.post{
                    if(token!=epoch||!enabled||closing){adapter?.closeProfileProxy(profile,p);return@post}
                    proxy=p as BluetoothHidDevice;handler.removeCallbacks(timeout);step()
                }}
                override fun onServiceDisconnected(profile:Int){handler.post{if(token==epoch&&!closing){proxy=null;state=state.copy(registered=false);clearConnection();if(cycle)fail("HID接口断开")else scheduleRecovery("HID接口断开")}}}
            }
            if(!safe(false){adapter?.getProfileProxy(context,listener,BluetoothProfile.HID_DEVICE)==true})fail("系统未提供HID设备接口")
        }else if(!state.registered){
            beginStage("register")
            val sdp=BluetoothHidDeviceAppSdpSettings("AndroidMouse Universal","Mouse Keyboard Consumer","WearShifter",BluetoothHidDevice.SUBCLASS1_COMBO,HidReports.descriptor)
            if(!safe(false){proxy?.registerApp(sdp,null,null,context.mainExecutor,callback(token))==true})fail("系统拒绝注册HID设备")
        }else if(target==null){cycle=false;handler.removeCallbacks(timeout);budget.succeeded();publish("已注册 · 等待配对",null)}
        else if(device?.address!=target?.address || !state.connected){
            beginStage("connect")
            if(!safe(false){proxy?.connect(target!!)==true})fail("无法发起连接，请检查目标设备蓝牙")
        }else ready()
    }
    private fun callback(token:Int)=object:BluetoothHidDevice.Callback(){
        override fun onAppStatusChanged(pluggedDevice:BluetoothDevice?,registered:Boolean){
            if(token!=epoch)return
            log("event=registration registered=$registered foreground=$foreground attempts=${budget.attempts}")
            state=state.copy(registered=registered)
            if(closing){if(!registered)finishClose();return}
            if(!registered){clearConnection();if(cycle)fail("HID注册被系统撤销") else scheduleRecovery("HID注册被系统撤销")}
            else{handler.removeCallbacks(timeout);if(cycle)step()else ensure();publish()}
        }
        override fun onConnectionStateChanged(peer:BluetoothDevice,status:Int){
            if(token!=epoch)return
            log("event=connection state=$status target=${peer.address}")
            if(status==BluetoothProfile.STATE_CONNECTED){
                if(peer.address==ignoredAddress || (target!=null && peer.address!=target?.address)){safe(false){proxy?.disconnect(peer)==true};return}
                target=peer;device=peer;state=state.copy(connected=true);reports.reset();releaseAll();ready()
            }else if(status==BluetoothProfile.STATE_DISCONNECTED){
                if(device?.address==peer.address||device==null){clearConnection();if(closing){finishClose();return}
                    if(stage=="disconnect"&&cycle){handler.removeCallbacks(timeout);step()}
                    else if(cycle)fail("目标连接断开") else scheduleRecovery("目标连接断开")}
            }
        }
        override fun onSetProtocol(peer:BluetoothDevice,protocol:Byte){if(token!=epoch)return;reports.reset(protocol==BluetoothHidDevice.PROTOCOL_BOOT_MODE);state=state.copy(boot=reports.boot);releaseAll();publish(error=if(reports.boot)"主机兼容模式：仅鼠标移动、按键和键盘可用" else null);log("event=protocol boot=${reports.boot}")}
        override fun onGetReport(peer:BluetoothDevice,type:Byte,id:Byte,size:Int){if(token!=epoch)return
            val data=if(type==BluetoothHidDevice.REPORT_TYPE_INPUT)reports.currentReport(id.toInt())else if(type==BluetoothHidDevice.REPORT_TYPE_OUTPUT&&id.toInt()==(if(reports.boot)1 else HidReports.KEYBOARD))byteArrayOf(led) else null
            if(data!=null)safe(false){proxy?.replyReport(peer,type,id,if(size>0)data.take(size).toByteArray()else data)==true}
            else safe(false){proxy?.reportError(peer,if(type==BluetoothHidDevice.REPORT_TYPE_INPUT)BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID else BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)==true}
        }
        override fun onSetReport(peer:BluetoothDevice,type:Byte,id:Byte,data:ByteArray){if(token!=epoch)return
            val okay=type==BluetoothHidDevice.REPORT_TYPE_OUTPUT&&id.toInt()==(if(reports.boot)1 else HidReports.KEYBOARD)&&data.size==1
            if(okay)led=data[0]
            safe(false){proxy?.reportError(peer,if(okay)BluetoothHidDevice.ERROR_RSP_SUCCESS else BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)==true}
        }
        override fun onInterruptData(peer:BluetoothDevice,id:Byte,data:ByteArray){if(token==epoch && id.toInt()==(if(reports.boot)1 else HidReports.KEYBOARD) && data.size==1)led=data[0]}
        override fun onVirtualCableUnplug(peer:BluetoothDevice){if(token!=epoch)return;target=null;preferences.edit().remove("lastHidHost").apply();clearConnection();cycle=false;handler.removeCallbacks(timeout);publish("主机已解除连接，请重新选择设备",null)}
    }
    private fun ready(){
        cycle=false;stage="";handler.removeCallbacks(timeout);handler.removeCallbacks(retry);budget.succeeded()
        device?.let{preferences.edit().putString("lastHidHost",it.address).putBoolean("hidSetupComplete",true).apply()}
        publish("已连接 ${safe("设备"){device?.name?:"设备"}}",null);pump()
    }
    private fun clearConnection(){device=null;reports.reset(false);mapper.reset();scrollMapper.reset();scrollX=0.0;scrollY=0.0;failureSince=null;state=state.copy(connected=false,boot=false);changed(state)}
    private fun scheduleRecovery(reason:String){if(!enabled||!foreground||closing)return;if(budget.blocked){publish("恢复失败3次 · 点击重试",budget.reason);return};cycle=false;publish("已暂停 · $reason，自动恢复中",reason);handler.removeCallbacks(retry);handler.postDelayed(retry,HidTuning.RETRY_MILLIS)}
    private fun fail(reason:String){
        if(!cycle)return
        cycle=false;handler.removeCallbacks(timeout);releaseAll();budget.failed(reason)
        log("event=recovery-failed attempt=${budget.attempts} blocked=${budget.blocked} reason=$reason")
        if(stage=="register"||stage=="proxy"){epoch++;safe(false){proxy?.unregisterApp()==true};proxy?.let{safe(Unit){adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE,it)}};proxy=null;state=state.copy(registered=false)}
        else device?.let{safe(false){proxy?.disconnect(it)==true}}
        clearConnection();publish(if(budget.blocked)"恢复失败3次 · 点击重试" else "恢复失败 · 稍后重试",reason)
        if(!budget.blocked){handler.removeCallbacks(retry);handler.postDelayed(retry,HidTuning.RETRY_MILLIS)}
    }
    private val reportPump=Runnable{pump()}
    private fun sendOne():Boolean {
        val peer=device?:return false;val report=reports.peek()?:return true
        val accepted=safe(false){proxy?.sendReport(peer,report.id,report.bytes)==true}
        if(accepted){reports.committed(report);submitted++;failureSince=null}
        else if(failureSince==null)failureSince=SystemClock.elapsedRealtime()
        return accepted
    }
    private fun pump(){
        handler.removeCallbacks(reportPump)
        if(!enabled||!foreground||!state.connected||closing)return
        if(reports.peek()!=null){sendOne()
            if(failureSince?.let{SystemClock.elapsedRealtime()-it>=InputTuning.WRITE_TIMEOUT_MILLIS}==true){if(!cycle){budget.begin();cycle=true};fail("HID报告发送持续失败");return}
            handler.postDelayed(reportPump,HidTuning.REPORT_INTERVAL_MILLIS)
        }
    }
    fun releaseAll(){reports.releaseAll();mapper.reset();scrollMapper.reset();scrollX=0.0;scrollY=0.0
        val expected=if(reports.boot)2 else 3;var accepted=0
        if(device!=null && hasPermissions()){repeat(expected){if(sendOne())accepted++}}
        log("event=release-all connected=${device!=null} accepted=$accepted/$expected")
        handler.removeCallbacks(reportPump)
        // 前台暂停时也重试未受理的零报告，避免必须再触摸才泵出抬键。
        if(enabled&&foreground&&!closing&&device!=null&&reports.peek()!=null)handler.postDelayed(reportPump,HidTuning.REPORT_INTERVAL_MILLIS)
    }
    fun discardMovement(){mapper.reset();reports.discardMotion();scrollMapper.reset();scrollX=0.0;scrollY=0.0}
    fun button(button:PointerButton,down:Boolean){if(!reports.button(button,down)){releaseAll();publish(error="输入队列已清空，请重新操作")};pump()}
    fun middleButton(down:Boolean){if(!reports.mouseButton(4,down)){releaseAll();publish(error="输入队列已清空，请重新操作")};pump()}
    fun pointer(x:Double,y:Double){val delta=settings.pointer(x,y,reports.buttons and 1!=0);reports.move(delta.dx,delta.dy);pump()}
    fun mapMotion(packet: MotionPacket, leftHeld: Boolean) = settings.drag(mapper.update(packet), leftHeld)
    fun motion(packet:MotionPacket){val delta=mapMotion(packet,reports.buttons and 1!=0);reports.move(delta.dx,delta.dy);pump()}
    fun scroll(vertical:Float,horizontal:Float){if(reports.boot){publish(error="主机兼容模式不支持滚轮");return}
        scrollX+=horizontal;scrollY+=vertical;val x=scrollX.toInt();val y=scrollY.toInt();scrollX-=x;scrollY-=y
        val scaled=scrollMapper.update(y,x,settings.scrollSpeed,settings.invertScroll)
        reports.move(0.0,0.0,scaled.first/HidTuning.SCROLL_PIXELS_PER_TICK,scaled.second/HidTuning.SCROLL_PIXELS_PER_TICK);pump()
    }
    fun key(key:RemoteKey,down:Boolean){if(!reports.key(key,down)){publish(error=if(state.boot)"主机兼容模式不支持多媒体键" else "按键队列已满");releaseAll()};pump()}
    fun settings(value:HidSettings){settings=value.sanitized();settings.configure(mapper);reports.discardMotion();scrollMapper.reset();scrollX=0.0;scrollY=0.0
        preferences.edit().also{edit->settings.storedValues().forEach{(key,value)->when(value){is Boolean->edit.putBoolean(key,value);is Number->edit.putFloat(key,value.toFloat())}};edit.apply()}
    }
    private fun loadSettings()=HidSettings.restored(preferences.all)

    fun submittedAndReset():Int{val count=submitted;submitted=0;return count}
    fun deactivate(done:()->Unit){enabled=false;foreground=false;closeInternal(true,done)}
    private fun closeInternal(disable:Boolean,done:(()->Unit)?){
        if(disable)enabled=false
        if(closing){val previous=closed;closed={previous?.invoke();done?.invoke()};return}
        handler.removeCallbacks(retry);handler.removeCallbacks(timeout);handler.removeCallbacks(reportPump);cycle=false;releaseAll()
        closing=true;closed=done
        safe(false){device?.let{proxy?.disconnect(it)}?:false}
        val accepted=safe(false){proxy?.unregisterApp()==true}
        if(proxy==null || (!accepted && device==null)){finishClose();return}
        handler.postDelayed(timeout,HidTuning.OPERATION_TIMEOUT_MILLIS)
    }
    private fun finishClose(){
        if(!closing)return
        handler.removeCallbacks(timeout);epoch++;proxy?.let{safe(Unit){adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE,it)}};proxy=null
        state=state.copy(registered=false);clearConnection();closing=false;val done=closed;closed=null;publish("已暂停",null);done?.invoke()
        if(enabled&&foreground)ensure()
    }
    fun close(){enabled=false;foreground=false;releaseAll();handler.removeCallbacksAndMessages(null);safe(false){proxy?.unregisterApp()==true};device?.let{safe(false){proxy?.disconnect(it)==true}};proxy?.let{safe(Unit){adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE,it)}};epoch++;proxy=null;context.unregisterReceiver(receiver)}
}
