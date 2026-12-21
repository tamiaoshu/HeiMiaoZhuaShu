package local.wearshifter.androidmouse

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import local.wearshifter.core.*
import androidx.activity.compose.BackHandler
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.launch

private val labels=mapOf(
    "play_pause" to "播放/暂停","prev" to "上一个","next" to "下一个","info" to "信息","guide" to "节目单",
    "exit" to "退出","subtitle" to "字幕","audio" to "音轨","aspect" to "画面比例","focus_plus" to "聚焦 +","focus_minus" to "聚焦 −",
    "red" to "红键","green" to "绿键","yellow" to "黄键","blue" to "蓝键",
    "on" to "开机","off" to "关机","power" to "电源","menu" to "菜单","settings" to "设置",
    "vol_down" to "音量 −","vol_up" to "音量 +","mute" to "静音","back" to "返回","input" to "信号源",
    "home" to "主页","ok" to "确认","up" to "上","down" to "下","left" to "左","right" to "右",
    "ch_up" to "频道 +","ch_down" to "频道 −","speed_up" to "风速 +","speed_down" to "风速 −",
    "speed" to "调速","mode" to "模式","fan" to "风量","swing" to "摆风","play" to "播放","stop" to "停止",
    "pause" to "暂停","eject" to "弹出","rew" to "快退","ff" to "快进","zoom_out" to "缩小","zoom_in" to "放大",
    "white" to "白光","bright_up" to "亮度 +","bright_down" to "亮度 −","rainbow" to "彩光",
    "color1" to "颜色 1","color2" to "颜色 2","color3" to "颜色 3","color4" to "颜色 4",
    "auto" to "自动","spot" to "定点","timer" to "定时","dock" to "回充","schedule" to "预约",
    "ion" to "负离子","light" to "灯光","cool" to "制冷","heat" to "制热","fan_only" to "送风",
    "dry" to "除湿","low" to "低","mid" to "中","medium" to "中","high" to "高","max" to "最大",
    "min" to "最小","quiet" to "静音","turbo" to "强劲","fixed" to "固定","vertical" to "上下",
    "horizontal" to "左右","both" to "双向","plus" to "升温","minus" to "降温"
)
private fun label(key:String)=labels[key] ?: key
private fun climateName(key:String):String {
    val value=key.lowercase()
    return when(value) {
        "heat_cool" -> "自动冷暖"
        "fan" -> "送风"
        "cold" -> "制冷"
        "ifeel","feel","feal" -> "体感"
        "ai" -> "智能"
        "money_saver","eco","econo" -> "节能"
        "humidity" -> "湿度"
        "sweep" -> "扫风"
        "hight" -> "高"
        "lo" -> "低"
        "med","middle" -> "中"
        "lowmedium","mediumlow" -> "中低"
        "mediumhigh" -> "中高"
        "highest","maximum","super high","superhigh" -> "超高"
        "lowest","ultralow" -> "超低"
        "hi-power","powerful" -> "强劲"
        "silent","silence" -> "静音"
        "sleep","night" -> "睡眠"
        "normal" -> "标准"
        "nature" -> "自然"
        "comfort" -> "舒适"
        "breeze" -> "微风"
        "diffuse" -> "柔风"
        "on" -> "摆风"
        "off","static","stop","stop_swing","swing off" -> "固定"
        "auto + no swing" -> "自动定风"
        "auto + swing" -> "自动摆风"
        "stop_swing_eko" -> "节能定风"
        "swing_eko" -> "节能摆风"
        "3dauto" -> "立体自动"
        "updown","vertical swing","vswing" -> "上下摆风"
        "horizontal swing","hswing" -> "左右摆风"
        "top" -> "最上"
        "bottom" -> "最下"
        "center" -> "居中"
        "up_off" -> "上定风"
        "mid_off" -> "中定风"
        "down_off" -> "下定风"
        "updown_off" -> "上下定风"
        else -> when {
            value.startsWith("level") || value=="l2" || value=="l4" -> value.last()+" 档"
            value.startsWith("position ") -> "位置 "+value.last()
            else -> labels[value] ?: key
        }
    }
}
private fun temperature(p:ClimatePoint,f:Boolean)=if(p.temperature==0.0) "" else
    p.temperature.toString().removeSuffix(".0")+if(f) "°F" else "°C"

@Composable
internal fun RemotePanel(store:ApplianceStore,profile:IrProfile,item:SavedAppliance?,index:Int,count:Int,
                         changeGroup:(Int)->Unit,save:(SavedAppliance)->Unit,remove:()->Unit,verified:()->Unit) {
    var remote by remember { mutableStateOf<IrRemote?>(null) }
    var failure by remember { mutableStateOf(false) }
    LaunchedEffect(profile) {
        try { remote=store.load(profile) }
        catch(e:CancellationException) { throw e }
        catch(_:Exception) { failure=true }
    }
    val device=remote
    if(device==null) {
        if(!failure) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            Text("此组码表读取失败。",color=Muted)
            if(count>1) TextButton(onClick={changeGroup((index+1)%count)}) { Text("换下一组") }
            if(item!=null) EditAppliance(item,save,remove)
        }
        return
    }
    val kind=ApplianceType.entries.first { it.code==profile.type }
    val isTrial=item==null
    var preview by remember { mutableStateOf(false) }
    var tested by remember { mutableStateOf(false) }
    var setting by remember { mutableStateOf(item?.setting ?: device.initial) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    val canSend=store.available && !busy
    fun send(key:String) {
        if(busy || !store.available) return
        val change=device.command(setting,key) ?: return
        busy=true
        scope.launch {
            try {
                store.transmit(change)
                setting=change.setting
                if(item!=null && setting!=item.setting) save(item.copy(setting=setting))
                tested=true
                message="已发出「"+label(key)+"」"
            } catch(e:CancellationException) { throw e }
              catch(e:IllegalStateException) { message=e.message ?: "发送失败，请重试" }
              catch(_:Exception) { message="红外发送失败，请检查发射器或换一组" }
            finally { busy=false }
        }
    }
    BackHandler(enabled=isTrial && preview) { preview=false }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom=24.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().clip(PanelShape).background(PadSurface).border(1.dp,Hairline,PanelShape)
            .padding(20.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
            Glyph(kind.icon,34.dp,Gold)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Text(profile.chineseName+" · "+kind.title,fontSize=19.sp,color=Ink,fontWeight=FontWeight.SemiBold)
                if(profile.models.isNotEmpty()) Text(profile.modelText,color=Muted,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                if(isTrial) Text("第 "+(index+1)+" / $count 组",color=GoldText,fontSize=14.sp)
            }
            if(item!=null) EditAppliance(item,save,remove,enabled=!busy)
        }
        if(isTrial) {
            Text(if(!store.available) "当前仅可预览，手机没有可用的红外发射器。"
                 else if(tested) "观察设备是否有反应。可以再试几个按键，确认匹配后保存。"
                 else "将手机顶部对准"+kind.title+"，点试发后观察设备反应。",color=Muted,fontSize=15.sp)
            val state=device.point(setting)
            val test=if(state!=null) "开机 · "+climateName(state.mode)+" "+temperature(state,profile.fahrenheit) else label(device.probe)
            ControlKey("试发 · "+test,Modifier.fillMaxWidth(),canSend,highlight=!tested) { send(device.probe) }
        }
        if(message.isNotEmpty() || !isTrial) Text(
            message.ifEmpty { "将手机顶部对准设备，点按遥控键" },color=if(message.isEmpty()) Muted else GoldText,fontSize=14.sp)
        if(isTrial) {
            var naming by remember { mutableStateOf(false) }
            if(tested || preview) {
                ControlKey(if(tested) "有反应，保存遥控器" else "保存这组按键",Modifier.fillMaxWidth(),!busy,highlight=true) { naming=true }
            }
            if(naming) NameRemote(profile.chineseName+kind.title,adding=true,dismiss={naming=false}) {
                if(tested) verified()
                save(SavedAppliance(profile.id,it,setting))
            }
            if(count>1) Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                ControlKey("上一组",Modifier.weight(1f),index>0 && !busy) { changeGroup(index-1) }
                ControlKey(if(index+1==count) "回到第一组" else if(tested) "无反应，下一组" else "下一组",
                    Modifier.weight(1.6f),!busy) { changeGroup((index+1)%count) }
            } else Text("只有这一组。若无反应，请返回品牌页使用跨品牌匹配。",color=Muted,fontSize=13.sp)
            TextButton(onClick={preview=!preview},modifier=Modifier.fillMaxWidth()) { Text(if(preview) "收起按键" else "预览按键") }
        }
        if(!isTrial || preview) {
            if(isTrial && store.available) Text("点按下方按键会发出红外信号",color=GoldText,fontSize=13.sp)
            if(device.climate) AirControls(device,setting,canSend,::send)
            else MediaControls(device.buttons,canSend,::send)
        }
    }
}

@Composable
private fun NameRemote(initial:String,adding:Boolean,dismiss:()->Unit,confirm:(String)->Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest=dismiss,title={ Text(if(adding) "保存遥控器" else "修改名称") },
        text={ OutlinedTextField(name,{ name=it.take(32) },singleLine=true,label={Text("名称，如客厅空调")}) },
        confirmButton={TextButton(onClick={dismiss();confirm(name.trim())},enabled=name.isNotBlank()) { Text("保存") }},
        dismissButton={TextButton(onClick=dismiss) { Text("取消") }})
}

@Composable
private fun EditAppliance(item:SavedAppliance,save:(SavedAppliance)->Unit,remove:()->Unit,enabled:Boolean=true) {
    var edit by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Box {
        RoundAction(Mark.SETTINGS,"管理遥控器",enabled=enabled,small=true) { edit=true }
        DropdownMenu(expanded=edit,onDismissRequest={edit=false}) {
            DropdownMenuItem(text={Text("修改名称")},onClick={edit=false;rename=true})
            DropdownMenuItem(text={Text("移除遥控器")},onClick={edit=false;deleting=true})
        }
    }
    if(rename) NameRemote(item.title,false,{rename=false}) { save(item.copy(title=it)) }
    if(deleting) AlertDialog(onDismissRequest={deleting=false},title={ Text("移除「"+item.title+"」？") },
        text={Text("只会删除本应用中保存的这台遥控器。")},
        confirmButton={TextButton(onClick=remove) { Text("移除") }},dismissButton={TextButton(onClick={deleting=false}) { Text("取消") }})
}

@Composable
private fun ControlKey(title:String,modifier:Modifier,enabled:Boolean,highlight:Boolean=false,action:()->Unit) {
    Row(modifier.heightIn(min=60.dp).alpha(if(enabled) 1f else .45f).clip(ToolShape)
        .background(if(highlight) GoldKey else Glass).border(1.dp,Hairline,ToolShape)
        .clickable(enabled=enabled,role=Role.Button,onClick=action).padding(horizontal=6.dp,vertical=12.dp),
        horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
        if(title=="电源") { Glyph(Mark.POWER,22.dp,if(highlight) OnGold else Gold); Spacer(Modifier.width(8.dp)) }
        Text(title,color=if(highlight) OnGold else Ink,fontWeight=FontWeight.Medium,
            textAlign=TextAlign.Center,fontSize=if(title=="−" || title=="+") 26.sp else 16.sp)
    }
}

@Composable
private fun AirControls(remote:IrRemote,setting:IrSetting,enabled:Boolean,send:(String)->Unit) {
    val point=remote.point(setting) ?: return
    val same=remote.options(point)
    val temp=temperature(point,remote.profile.fahrenheit)
    Column(Modifier.fillMaxWidth().clip(PanelShape).background(PadSurface).border(1.dp,Hairline,PanelShape)
        .padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Text(if(setting.power) "上次指令 · 开机" else "待开机",color=Muted,fontSize=14.sp)
        Text(temp.ifEmpty { climateName(point.mode) },color=GoldText,fontWeight=FontWeight.Medium,fontSize=48.sp)
        Text(listOfNotNull(climateName(point.mode),point.fan.takeIf { it.isNotBlank() }?.let { "风量 "+climateName(it) },
            point.swing.takeIf { it.isNotBlank() }?.let { climateName(it) })
            .joinToString("   ·   "),color=Ink,fontSize=14.sp)
    }
    if(same.any { it.temperature!=point.temperature }) Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        ControlKey("−",Modifier.weight(1f),enabled && same.any { it.temperature<point.temperature }) { send("minus") }
        ControlKey("+",Modifier.weight(1f),enabled && same.any { it.temperature>point.temperature }) { send("plus") }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        ControlKey("开机",Modifier.weight(1f),enabled,highlight=true) { send("on") }
        ControlKey("关机",Modifier.weight(1f),enabled) { send("off") }
    }
    val keys=listOfNotNull("mode".takeIf { remote.modes.size>1 },"fan".takeIf { same.any { it.fan!=point.fan } },
        "swing".takeIf { same.any { it.swing!=point.swing } })
    if(keys.isNotEmpty()) Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        for(key in keys) ControlKey(label(key),Modifier.weight(1f),enabled) { send(key) }
    }
    Text("调温或切换模式、风量、摆风时会开机。显示的是遥控设置，实际状态以空调为准。",color=Muted,fontSize=13.sp)
}

@Composable
private fun MediaControls(buttons:List<String>,enabled:Boolean,send:(String)->Unit) {
    val remaining=buttons.toMutableList()
    @Composable fun keys(row:List<String>) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            row.forEach { key ->
                if(key.isEmpty()) Spacer(Modifier.weight(1f))
                else ControlKey(label(key),Modifier.weight(1f),enabled,key=="power" || key=="ok" || key=="on") { send(key) }
            }
        }
    }
    fun take(vararg names:String)=names.filter { remaining.remove(it) }
    val power=take("power","on","off")
    if(power.isNotEmpty()) keys(power)
    val volume=take("vol_down","mute","vol_up")
    if(volume.isNotEmpty()) keys(volume)
    if(buttons.containsAll(listOf("up","down","left","right"))) {
        take("up","down","left","right")
        keys(listOf("","up",""))
        keys(listOf("left",if(remaining.remove("ok")) "ok" else if(remaining.remove("play")) "play" else "","right"))
        keys(listOf("","down",""))
    }
    val basic=take("back","home","menu","input","settings","ch_down","ch_up")
    val numbers=take("1","2","3","4","5","6","7","8","9","0")
    (basic+remaining).chunked(3).forEach { keys(it) }
    numbers.chunked(3).forEach { keys(if(it==listOf("0")) listOf("","0","") else it) }
}
