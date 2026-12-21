package local.wearshifter.androidmouse

import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.wearshifter.core.*

@Composable internal fun HidSetupDialog(state:HidState,onPermission:()->Unit,onBluetooth:()->Unit,onDiscover:()->Unit,onDevices:()->Unit,onRetry:()->Unit,onDismiss:()->Unit){
    val index=when(state.setup){HidSetup.PERMISSION->0;HidSetup.BLUETOOTH,HidSetup.PREPARING->1;HidSetup.DISCOVERABLE->1;HidSetup.PAIR->2;HidSetup.CONFIRM->3;HidSetup.CONNECTING->4;HidSetup.COMPLETE->5}
    AlertDialog(onDismissRequest=onDismiss,title={Text("首次连接通用鼠标")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        listOf("授予附近设备权限","开启本机可被发现","在对方蓝牙设置中选择这部手机","核对并确认两侧系统配对码","等待鼠标连接").forEachIndexed{i,label->Text("${if(i<index)"✓" else "${i+1}."} $label",color=if(i==index)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)}
        Text(when(state.setup){HidSetup.PERMISSION->"先允许蓝牙附近设备权限。";HidSetup.BLUETOOTH->"请开启蓝牙。";HidSetup.PREPARING->"正在准备连接，请保持应用前台。";HidSetup.DISCOVERABLE->"系统会询问是否允许其他设备发现手机。";HidSetup.PAIR->"打开电视、电脑或iPad的蓝牙设置，选择手机；配对提示会由系统显示。";HidSetup.CONFIRM->"在两台设备的系统提示中核对并确认配对码，完成后会自动继续。";HidSetup.CONNECTING->"配对已完成，正在自动连接。";HidSetup.COMPLETE->"已连接，可以使用。"},fontSize=13.sp)
        if(state.blocked){Text(state.error?:"恢复失败3次");Button(onClick=onRetry){Text("重试")}}
        else when(state.setup){HidSetup.PERMISSION->Button(onClick=onPermission){Text("允许附近设备")};HidSetup.BLUETOOTH->Button(onClick=onBluetooth){Text("开启蓝牙")};HidSetup.DISCOVERABLE->Button(onClick=onDiscover,enabled=!state.busy){Text("让本机可被发现")};HidSetup.PAIR->OutlinedButton(onClick=onDiscover,enabled=!state.busy){Text("重新开启可被发现")};else->Unit}
        if(state.peers.isNotEmpty())TextButton(onClick=onDevices){Text("选择已配对设备（可跳过重复配对）")}
    }},confirmButton={TextButton(onClick=onDismiss){Text("稍后")}})
}
@Composable internal fun HidDevicesDialog(state:HidState,onSelect:(String)->Unit,onForget:(String)->Unit,onDiscover:()->Unit,onRetry:()->Unit,onDismiss:()->Unit){
    var forget by remember{mutableStateOf<HidPeer?>(null)}
    AlertDialog(onDismissRequest=onDismiss,title={Text("通用鼠标 · 设备与配对")},text={Column(Modifier.heightIn(max=460.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text(state.status);state.error?.let{Text(it,color=MaterialTheme.colorScheme.error,fontSize=13.sp)}
        if(state.blocked)Button(onClick=onRetry){Text("重试")}
        Button(onClick=onDiscover,enabled=state.registered&&!state.busy){Text("让本机可被发现（5分钟）")}
        if(state.peers.isEmpty())Text("尚无已配对设备；请先开启可发现并在对方系统配对。")
        for(peer in state.peers){HorizontalDivider();Text(peer.name);Text(if(peer.connected)"已连接" else if(peer.address==state.target)"当前目标" else "已配对",fontSize=12.sp)
            Row{TextButton(onClick={onSelect(peer.address)},enabled=!state.busy){Text(if(peer.connected)"已连接"else"连接")};TextButton(onClick={forget=peer},enabled=!state.busy){Text("取消配对（系统）")}}
        }
    }},confirmButton={TextButton(onClick=onDismiss){Text("完成")}})
    forget?.let{peer->AlertDialog(onDismissRequest={forget=null},title={Text("取消 ${peer.name} 的配对")},text={Text("Android没有向普通应用提供直接取消配对的公开接口。将打开系统蓝牙页，请在该设备的详情中取消配对；返回后列表自动更新。")},confirmButton={TextButton(onClick={forget=null;onForget(peer.address)}){Text("打开系统蓝牙")}},dismissButton={TextButton(onClick={forget=null}){Text("取消")}})}
}
@Composable private fun Choice(label:String,value:Double,choices:List<Double>,onValue:(Double)->Unit){
    var expanded by remember{mutableStateOf(false)}
    Row(verticalAlignment=Alignment.CenterVertically){Text(label,Modifier.weight(1f));Box{TextButton(onClick={expanded=true}){Text(value.toString())};DropdownMenu(expanded,onDismissRequest={expanded=false}){choices.forEach{choice->DropdownMenuItem(text={Text(choice.toString())},onClick={expanded=false;onValue(choice)})}}}}
}
@Composable private fun Flag(label:String,value:Boolean,onValue:(Boolean)->Unit){Row(verticalAlignment=Alignment.CenterVertically){Text(label,Modifier.weight(1f));Switch(value,onCheckedChange=onValue)}}
@Composable internal fun HidSettingsDialog(value:HidSettings,onValue:(HidSettings)->Unit,onDismiss:()->Unit){
    AlertDialog(onDismissRequest=onDismiss,title={Text("通用鼠标调校")},text={Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState())){
        Text("立即生效并保存。触控板沿用手指速度加速；下列角度死区和角度加速只影响陀螺仪。",fontSize=12.sp)
        Choice("灵敏度",value.sensitivity,HidTuning.sensitivityChoices){onValue(value.copy(sensitivity=it))}
        Flag("反转左右（X）",value.invertX){onValue(value.copy(invertX=it))};Flag("反转上下（Y）",value.invertY){onValue(value.copy(invertY=it))}
        Choice("陀螺仪死区",value.deadzone,HidTuning.deadzoneChoices){onValue(value.copy(deadzone=it))}
        Flag("陀螺仪加速",value.acceleration){onValue(value.copy(acceleration=it))}
        Choice("加速强度（0.5弱/1标准/1.5强）",value.strength,HidTuning.accelerationStrengthChoices){onValue(value.copy(strength=it))}
        Flag("拖拽精细（左键约半速）",value.dragPrecision){onValue(value.copy(dragPrecision=it))}
        Choice("滚动速度",value.scrollSpeed,HidTuning.scrollSpeedChoices){onValue(value.copy(scrollSpeed=it))}
        Flag("反转滚动方向",value.invertScroll){onValue(value.copy(invertScroll=it))}
    }},confirmButton={TextButton(onClick=onDismiss){Text("完成")}})
}
@Composable private fun RemoteButton(label:String,enabled:Boolean,onChange:(Boolean)->Unit,modifier:Modifier=Modifier){
    Surface(modifier.height(72.dp).alpha(if(enabled)1f else .35f).semantics{role=Role.Button;contentDescription=label;if(!enabled)disabled();onClick{if(enabled){onChange(true);onChange(false);true}else false}}
        .pointerInput(enabled){if(enabled)awaitEachGesture{val down=awaitFirstDown(requireUnconsumed=false);down.consume();onChange(true);try{do{val event=awaitPointerEvent();event.changes.forEach{it.consume()}}while(event.changes.any{it.pressed})}finally{onChange(false)}}},shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.secondaryContainer){Box(contentAlignment=Alignment.Center){Text(label,fontSize=21.sp)}}
}
@Composable internal fun RemotePanel(controller:MouseController,enabled:Boolean,boot:Boolean,modifier:Modifier){
    Column(modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
        fun key(k:RemoteKey):(Boolean)->Unit={down->controller.remoteKey(k,down)}
        Row(Modifier.fillMaxWidth()){Spacer(Modifier.weight(1f));RemoteButton("↑",enabled,key(RemoteKey.UP),Modifier.weight(1f));Spacer(Modifier.weight(1f))}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){RemoteButton("←",enabled,key(RemoteKey.LEFT),Modifier.weight(1f));RemoteButton("确认",enabled,key(RemoteKey.ENTER),Modifier.weight(1f));RemoteButton("→",enabled,key(RemoteKey.RIGHT),Modifier.weight(1f))}
        Row(Modifier.fillMaxWidth()){Spacer(Modifier.weight(1f));RemoteButton("↓",enabled,key(RemoteKey.DOWN),Modifier.weight(1f));Spacer(Modifier.weight(1f))}
        for(row in listOf(listOf("返回" to RemoteKey.BACK,"主页" to RemoteKey.HOME,"Esc" to RemoteKey.ESC),listOf("音量−" to RemoteKey.VOLUME_DOWN,"静音" to RemoteKey.MUTE,"音量＋" to RemoteKey.VOLUME_UP),listOf("上一首" to RemoteKey.PREVIOUS,"播放/暂停" to RemoteKey.PLAY_PAUSE,"下一首" to RemoteKey.NEXT))){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){row.forEach{(label,k)->RemoteButton(label,enabled&&(!boot||k.consumer==null),key(k),Modifier.weight(1f))}}
        }
        RemoteButton("鼠标中键",enabled,controller::remoteMiddle,Modifier.fillMaxWidth())
        if(boot)Text("主机兼容模式不支持滚轮和多媒体键",fontSize=12.sp)
    }
}
