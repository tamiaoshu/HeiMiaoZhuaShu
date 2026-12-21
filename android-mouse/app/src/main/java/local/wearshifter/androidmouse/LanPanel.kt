package local.wearshifter.androidmouse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.wearshifter.core.LanComputer

@Composable
internal fun NetworkSelector(state: MouseState, controller: MouseController) {
    val network=controller.network
    val saved=network.saved
    var ip by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    val ready = !state.switching && !state.voiceActive && !state.networkPairing
    Column(Modifier.fillMaxWidth().clip(ToolShape).background(Glass).padding(14.dp),
        verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth().clickable(ready) { controller.useNetwork() },
            verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("局域网直连",fontSize=16.sp,color=GoldText)
                Text(if (state.direct && saved!=null) saved.name+"  ·  "+saved.address else "电脑接网线也能用，无需蓝牙",
                    fontSize=12.sp,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            Text(if (network.scanning) "搜索中…" else if (state.direct) "重新搜索" else "搜索电脑",color=Gold,fontSize=14.sp)
        }
        if (state.direct) {
            if (state.phoneAddress!=null) {
                Text("手机 IP   "+state.phoneAddress, color=GoldText, fontSize=19.sp)
                Text("电脑端点「输入手机 IP」，填入上方地址。已配对的电脑会自动重连。",color=Muted,fontSize=13.sp)
                if (state.networkPairing) TextButton(onClick=controller::cancelNetwork) { Text("取消等待") }
                else TextButton(onClick=controller::forgetNetwork) { Text("忘记电脑") }
            } else if (state.networkPairing) {
                Text(state.status, color=GoldText)
                TextButton(onClick=controller::cancelNetwork) { Text("取消配对") }
            } else {
                if (!state.connected) Text("在 Windows 接收端点「开始配对」再搜索。找不到电脑时，可点下方「由电脑连接」。",color=Muted,fontSize=13.sp)
                state.error?.let { Text(it,color=GoldText,fontSize=13.sp) }
                network.notice?.let { Text(it,color=Muted,fontSize=13.sp) }
                network.found.forEach { pc ->
                    Row(Modifier.fillMaxWidth().clickable(ready) { controller.connectNetwork(pc) }.padding(vertical=8.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Text(pc.name+"  ·  "+pc.address,Modifier.weight(1f),color=Ink,fontSize=14.sp,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(if (pc.fingerprint==saved?.fingerprint) "连接" else "配对",color=Gold,fontSize=14.sp)
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick={manual=!manual}) { Text(if (manual) "收起 IP" else "输入电脑 IP") }
                    if (!state.connected) TextButton(enabled=ready,onClick=controller::letComputerConnect) { Text("由电脑连接") }
                    if (saved!=null) TextButton(enabled=ready,onClick=controller::forgetNetwork) { Text("忘记电脑",color=Muted) }
                }
                if (manual) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    OutlinedTextField(ip,{ value -> if (value.length<=15) ip=value.filter { it in '0'..'9' || it=='.' } },
                        Modifier.weight(1f),label={Text("电脑 IPv4 地址")},placeholder={Text("192.168.1.10")},
                        singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Ascii))
                    TextButton(enabled=ready && ip.isNotBlank(),onClick={controller.connectNetwork(LanComputer(ip,"Windows",null))}) {
                        Text("连接")
                    }
                }
            }
        }
    }
}
