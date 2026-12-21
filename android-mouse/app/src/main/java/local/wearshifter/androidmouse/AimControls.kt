package local.wearshifter.androidmouse

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.wearshifter.core.AimMap
import local.wearshifter.core.AimMapping
import local.wearshifter.core.AimStability

@Composable
internal fun ChoiceRow(names: List<String>, current: Int, enabled: Boolean=true, choose: (Int)->Unit) {
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(Color(0x77101419)).padding(3.dp)) {
        names.forEachIndexed { i,name ->
            val active=i==current
            Box(Modifier.weight(1f).height(39.dp).clip(CircleShape)
                .background(if (active) Color(0xff44474b) else Color.Transparent)
                .semantics { selected=active }.clickable(enabled,role=Role.Tab) { if (!active) choose(i) },
                contentAlignment=Alignment.Center) {
                Text(name,color=if (active) GoldText else Muted,fontSize=14.sp,fontWeight=FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun AimModeControl(controller: MouseController, state: MouseState, modifier: Modifier) {
    val aim=controller.aim
    val screen=aim.selected ?: return
    val enabled=!state.calibrating && state.pressed.isEmpty()
    Row(modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.height(43.dp).clip(CircleShape).background(Glass).border(1.dp,Hairline,CircleShape)
            .clickable(enabled=enabled,role=Role.Button,onClickLabel=if(controller.aiming) "切到相对移动" else "切到屏幕指向") {
                controller.setAimMode(!controller.aiming)
            }.padding(horizontal=15.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            Glyph(Mark.SWITCH,17.dp,Gold)
            Text(if(controller.aiming) "屏幕指向" else "相对移动",color=GoldText,fontWeight=FontWeight.Medium,fontSize=14.sp)
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.height(43.dp).clip(CircleShape).clickable(enabled=enabled && controller.aiming,role=Role.Button,
            onClickLabel="指向设置",onClick=aim::settings).padding(horizontal=8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            Glyph(Mark.DEVICE,16.dp,Muted)
            Text(aim.title(screen),color=Muted,fontSize=13.sp)
            if (controller.aiming) Glyph(Mark.DOWN,12.dp,Muted)
        }
    }
}

@Composable
internal fun AimCalibrationButtons(controller:MouseController,state:MouseState,modifier:Modifier) {
    Row(modifier,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        for (five in listOf(false,true)) {
            Row(Modifier.height(46.dp).clip(CircleShape).background(Glass).border(1.dp,Hairline,CircleShape)
                .clickable(enabled=state.pressed.isEmpty(),role=Role.Button) { controller.calibrateScreen(five) }
                .padding(horizontal=17.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                Glyph(if(five) Mark.CORNERS else Mark.AIM,19.dp,Gold)
                Text(if(five) "五点校准" else "中心校准",fontSize=14.sp,color=Ink,fontWeight=FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun AimSetup(controller: MouseController) {
    val aim=controller.aim
    val selected=aim.selected ?: return
    Box(Modifier.fillMaxSize().clip(PanelShape).background(PadSurface).border(1.dp,Hairline,PanelShape),
        contentAlignment=Alignment.Center) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=19.dp,vertical=16.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(13.dp)) {
            if (aim.calibrating) {
                AimProgress(aim)
            } else {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(if(aim.followsCursor) "跟随鼠标所在屏幕" else "控制屏幕",Modifier.weight(1f),color=Ink,fontSize=15.sp,fontWeight=FontWeight.Medium)
                    TextButton(onClick=aim::refresh,modifier=Modifier.height(38.dp)) { Text("刷新列表",fontSize=13.sp) }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    aim.displays.forEach { item ->
                        val active=selected==item
                        val shape=RoundedCornerShape(13.dp)
                        Row(Modifier.height(46.dp).clip(shape).background(if(active) Color(0x18ffcc66) else GlassColor)
                            .border(1.dp,if(active) Gold.copy(.7f) else Hairline,shape)
                            .semantics { this.selected=active }.clickable(enabled=!aim.followsCursor || controller.state.running) {
                                controller.selectScreen(item)
                            }.padding(horizontal=12.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Glyph(Mark.DEVICE,17.dp,if(active) Gold else Muted)
                            Text(aim.title(item),color=if(active) GoldText else Ink,fontSize=14.sp)
                            if (item.id in aim.remembered) Text("已记忆",color=Color(0xff85debe),fontSize=11.sp)
                        }
                    }
                }
                HorizontalDivider(color=Hairline)
                ChoiceRow(listOf("匀速指向","省力指向","自然指向"),aim.mapping.ordinal) {
                    aim.chooseMapping(AimMapping.entries[it])
                }
                if (aim.mapping==AimMapping.COMFORT) {
                    val corners=(aim.saved ?: AimMap.comfort).corners
                    val width=corners.sumOf { kotlin.math.abs(it.x) } / 4 * aim.scale
                    val height=corners.sumOf { kotlin.math.abs(it.y) } / 4 * aim.scale
                    Column {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Text("转动幅度",Modifier.weight(1f),color=Ink,fontSize=14.sp)
                            Text("左右约 %.1f°   上下约 %.1f°".format(width,height),color=GoldText,fontSize=13.sp)
                        }
                        Slider(aim.scale,aim::setRange,valueRange=.65f..1.5f,steps=16)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            Text("更省力",fontSize=12.sp,color=Muted)
                            Text("更精细",fontSize=12.sp,color=Muted)
                        }
                    }
                }
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("指针防抖",color=Ink,fontSize=14.sp,fontWeight=FontWeight.Medium)
                    ChoiceRow(listOf("跟手","均衡","更稳"),aim.stability.ordinal) {
                        aim.chooseStability(AimStability.entries[it])
                    }
                }
                val needFive=aim.natural && aim.saved==null
                val description=when {
                    aim.uniform -> "全屏沿用相对移动的速度曲线，靠近边缘不加速。要按五点校准的角度定位，请选省力或自然指向。"
                    needFive -> "首次请对准屏幕中心和四角，按真实方向建立范围。"
                    aim.saved!=null -> "已记忆这块屏幕的五点范围。下次连接自动沿用。"
                    aim.hasMemory -> "已记忆转动幅度和防抖设置，切换回来可直接使用。"
                    else -> "可直接使用。需要自定四角范围时，再做五点校准。"
                }
                Text(aim.notice ?: description,Modifier.fillMaxWidth(),fontSize=13.sp,lineHeight=20.sp,
                    color=if(aim.notice!=null) GoldText else Muted)
                Button(onClick=controller::useScreen,modifier=Modifier.fillMaxWidth().height(48.dp)) {
                    Text(if(needFive) "使用省力指向" else if(aim.hasMemory) "使用记忆" else "直接使用")
                }
                if (needFive) {
                    Button(onClick={ controller.calibrateScreen(true) },modifier=Modifier.fillMaxWidth().height(48.dp)) { Text("五点校准") }
                }
            }
        }
    }
}
private val GlassColor=Color(0xff30353d)

@Composable
private fun AimProgress(aim:AimSession) {
    val step=aim.step
    val labels=listOf("正中","左上角","右上角","右下角","左下角","正中")
    val title=when {
        !aim.full -> "中心校准"
        step==5 -> "中心复核"
        else -> "五点校准   ${step+1} / 5"
    }
    Text(aim.title(aim.selected!!)+"  ·  "+title,color=GoldText,fontSize=14.sp)
    if (aim.uniform && aim.full) {
        Text("中心立即生效，四角范围保存在「省力指向」。",fontSize=13.sp,color=Muted)
    }
    Canvas(Modifier.widthIn(max=290.dp).fillMaxWidth().aspectRatio(1.78f).clip(ToolShape)
        .background(Color(0xff14191f)).border(1.dp,Hairline,ToolShape).padding(21.dp)) {
        val points=listOf(center,Offset.Zero,Offset(size.width,0f),Offset(size.width,size.height),Offset(0f,size.height))
        for ((i,p) in points.withIndex()) {
            val active=if(step==5) i==0 else i==step
            val color=if(active) Gold else if(i<step) Color(0xff85debe) else Muted.copy(.5f)
            drawCircle(color,if(active) 6.dp.toPx() else 4.dp.toPx(),p)
            if(active) drawCircle(color,14.dp.toPx(),p,style=Stroke(1.5.dp.toPx()))
        }
        aim.preview?.let { point ->
            val p=Offset(size.width*point.x.toFloat(),size.height*point.y.toFloat())
            drawCircle(Color(0xff11151b),9.dp.toPx(),p)
            drawCircle(Color.White,7.dp.toPx(),p)
            drawCircle(Color(0xffffb324),5.dp.toPx(),p)
        }
    }
    Text("请指向"+labels[step],fontWeight=FontWeight.SemiBold,fontSize=22.sp,color=Ink)
    LinearProgressIndicator(progress={aim.progress/20f},modifier=Modifier.fillMaxWidth(.8f).height(5.dp).clip(CircleShape))
    Text(aim.hint ?: if(step in 1..4 && !aim.manual && aim.progress==0) "将金色指针移到亮角，停稳半秒" else "停稳半秒，振动后自动确认",
        color=Muted,fontSize=14.sp,lineHeight=20.sp,textAlign=TextAlign.Center)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
        TextButton(onClick={ aim.cancel() }) { Text("取消校准") }
        if(step>0) OutlinedButton(onClick=aim::back) { Text("上一步") }
        if(step in 1..4) Button(onClick=aim::useCurrentCorner,enabled=!aim.manual,
            contentPadding=PaddingValues(horizontal=12.dp)) { Text(if(aim.manual) "停稳确认" else "记录此角") }
    }
}
