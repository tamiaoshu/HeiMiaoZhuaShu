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
import kotlinx.coroutines.*
import androidx.compose.ui.platform.LocalContext
import local.wearshifter.core.*
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat

internal enum class ApplianceType(val code:String,val title:String,val icon:Mark) {
    AC("ac","空调",Mark.AC), TV("tv","电视",Mark.TV), PROJECTOR("projector","投影仪",Mark.PROJECTOR),
    PLAYER("streaming","电视盒子",Mark.PLAY), FAN("fan","风扇",Mark.FAN), STB("stb","机顶盒",Mark.BOX),
    LIGHT("light","灯光",Mark.LIGHT), PURIFY("air_purifier","空气净化器",Mark.PURIFY),
    AUDIO("audio","音响",Mark.AUDIO), DISC("disc","DVD",Mark.DISC), VACUUM("vacuum","扫地机",Mark.VACUUM),
    OTHER("other","其他遥控",Mark.REMOTE)
}

class UniversalControlActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window,false)
        WindowInsetsControllerCompat(window,window.decorView).isAppearanceLightStatusBars=false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val store=ApplianceStore(this)
        val vivo=packageManager.getLaunchIntentForPackage("com.vivo.smartremote")
        setContent {
            MaterialTheme(colorScheme=mouseColors) {
                RemoteHome(store,::finish,
                    bluetooth=if (Build.VERSION.SDK_INT>=28) ({ setResult(RESULT_OK); finish() }) else null,
                    vivo=vivo?.let { intent -> {
                        runCatching { startActivity(intent) }.onFailure {
                            Toast.makeText(this,"请在桌面打开 vivo 智能遥控",Toast.LENGTH_SHORT).show()
                        }
                        Unit
                    } })
            }
        }
    }
}

@Composable
private fun RemoteHome(store:ApplianceStore,exit:()->Unit,bluetooth:(()->Unit)?,vivo:(()->Unit)?) {
    var catalog by remember { mutableStateOf<List<IrProfile>?>(null) }
    var saved by remember { mutableStateOf(store.read()) }
    var type by remember { mutableStateOf<ApplianceType?>(null) }
    var photo by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val context=LocalContext.current
    val book=remember(context) { SampleBook(context) }
    val photos=remember { PhotoState() }
    val scope=rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var trials by remember { mutableStateOf(emptyList<IrProfile>()) }
    var current by remember { mutableStateOf<SavedAppliance?>(null) }
    var index by remember { mutableIntStateOf(0) }
    val homeState=rememberLazyListState()
    val brandState=rememberLazyListState()
    LaunchedEffect(store) {
        catalog=try { store.catalog() } catch(e:CancellationException) { throw e } catch(_:Exception) { emptyList() }
    }
    val profiles=remember(catalog) { catalog.orEmpty().associateBy { it.id } }
    val category=type
    val item=current
    val selected=if (item!=null) profiles[item.profileId] else trials.getOrNull(index)
    val back:()->Unit={
        when {
            item!=null -> current=null
            trials.isNotEmpty() -> trials=emptyList()
            photo && photos.manual -> { photos.manual=false;type=photos.kind;query="" }
            photo -> { photo=false;photos.clear() }
            type!=null -> type=null
            else -> exit()
        }
    }
    BackHandler(onBack=back)
    fun persist(items:List<SavedAppliance>) { store.write(items); saved=items }
    Column(Modifier.fillMaxSize().background(Graphite).safeDrawingPadding().imePadding().padding(horizontal=18.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(13.dp)) {
            RoundAction(Mark.LEFT,"返回",small=true,action=back)
            Text(item?.title ?: when {
                selected!=null -> "匹配"+ApplianceType.entries.first { it.code==selected.type }.title
                photo && !photos.manual -> "拍照匹配"
                else -> category?.let { it.title+"品牌" } ?: "通用控制"
            },
                Modifier.weight(1f),color=Ink,fontSize=22.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
            if (catalog!=null) Text(if(store.available) "红外可用" else "无红外",color=if(store.available) GoldText else Muted,fontSize=13.sp)
        }
        when {
            selected!=null -> key(selected.id,item?.id) {
                RemotePanel(store,selected,item,index,trials.size,changeGroup={ index=it },
                    verified={
                        val observation=photos.shot
                        val reference=photos.reference
                        if(photo && photos.keep && (observation!=null || reference?.personal==true)) {
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        if(observation!=null) {
                                            book.keep(observation,selected.type,selected.brand,selected.modelText.ifBlank { selected.chineseName },selected.id)
                                        } else if(reference!=null) book.link(reference.file,selected)
                                    }
                                } catch(e:CancellationException) { throw e }
                                  catch(_:Exception) { Toast.makeText(context,"已保存遥控器，照片未能保存",Toast.LENGTH_SHORT).show() }
                            }
                        }
                    },
                    save={ updated ->
                        if(photo) { photos.clear();photo=false }
                        persist(if(item==null) listOf(updated)+saved else saved.map { if (it.id==updated.id) updated else it })
                        type=null
                        trials=emptyList()
                        current=updated
                    }, remove={
                        persist(saved.filterNot { it.id==item?.id })
                        current=null
                    })
            }
            item!=null -> {
                Text("这组码表已不可用，请重新添加。",color=Muted)
                TextButton(onClick={ persist(saved.filterNot { it.id==item.id });current=null }) { Text("移除此遥控器") }
            }
            photo && !photos.manual -> {
                if(catalog==null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else MatchPhoto(catalog.orEmpty(),book,photos,vivo,choose={ options -> index=0;trials=options },
                    manual={ kind -> photos.manual=true;type=kind;query="" })
            }
            category!=null -> {
                val brands=remember(category,catalog) { IrBrands(profiles.values.filter { it.type==category.code }) }
                val matches=remember(brands,query) { brands.filter(query) }
                LaunchedEffect(query,category) { brandState.scrollToItem(0) }
                OutlinedTextField(value=query,onValueChange={ query=it.take(80) },modifier=Modifier.fillMaxWidth(),
                    singleLine=true,shape=ToolShape,placeholder={ Text("搜索品牌、英文名或型号") },
                    trailingIcon={ if(query.isNotEmpty()) TextButton(onClick={query=""}) { Text("清空") } })
                fun begin(options:List<IrProfile>) { index=0;trials=options }
                LazyColumn(Modifier.fillMaxSize(),state=brandState,contentPadding=PaddingValues(vertical=14.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if(!photo && query.isBlank()) item {
                        RemoteRow(Mark.CORNERS,"拍照匹配","拍遥控器或选择相册截图") { photos.clear(category);photo=true }
                    }
                    item {
                        RemoteRow(Mark.SWITCH,"跨品牌匹配",if(matches.isEmpty()) "未找到品牌，按常用方案逐组试键" else "不知道品牌时，从常用方案开始试") { begin(brands.all) }
                    }
                    items(matches,key={ it.first().brandKey }) { group ->
                        val p=group.first()
                        RemoteRow(null,p.label,p.modelText,group.size.toString()+" 组") { begin(group) }
                    }
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize(),state=homeState,contentPadding=PaddingValues(bottom=22.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(catalog==null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if(profiles.isEmpty()) item { Text("读取离线码库失败，请重新打开通用控制。",color=GoldText) }
                else {
                    if(!store.available) item { Text("此手机未检测到红外发射器，可预览按键或使用蓝牙遥控。",color=Muted) }
                    if(saved.isNotEmpty()) item { SectionLabel("我的遥控器") }
                    items(saved,key={ it.id }) { entry ->
                        val profile=profiles[entry.profileId]
                        val kind=ApplianceType.entries.find { it.code==profile?.type }
                        RemoteRow(kind?.icon ?: Mark.REMOTE,entry.title,
                            if(profile==null) "码表不可用" else profile.chineseName+" · "+kind?.title) { current=entry }
                    }
                    item { RemoteRow(Mark.CORNERS,"拍照匹配","遥控器图库 · 按外观找型号 · 批量导入") { photos.clear();photo=true } }
                    item { SectionLabel("添加红外遥控器") }
                    items(ApplianceType.entries.filter { kind -> profiles.values.any { it.type==kind.code } }.chunked(3)) { row ->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            row.forEach { kind ->
                                Column(Modifier.weight(1f).clip(ToolShape).background(Glass).border(1.dp,Hairline,ToolShape)
                                    .clickable(role=Role.Button) { query="";type=kind }.padding(vertical=17.dp),
                                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(9.dp)) {
                                    Glyph(kind.icon,28.dp,Gold)
                                    Text(kind.title,fontSize=14.sp,color=Ink)
                                }
                            }
                            repeat(3-row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                if(bluetooth!=null || vivo!=null) item { SectionLabel("其他控制方式") }
                if(bluetooth!=null) item { RemoteRow(Mark.REMOTE,"蓝牙电视遥控","切换到通用鼠标连接电视",action=bluetooth) }
                if(vivo!=null) item { RemoteRow(Mark.CORNERS,"vivo 智能遥控","打开原有设备、拍照添加或扫一扫",action=vivo) }
            }
        }
    }
}

@Composable
private fun SectionLabel(title:String) {
    Text(title,Modifier.padding(top=9.dp,bottom=2.dp),fontWeight=FontWeight.Medium,fontSize=16.sp,color=Ink)
}

@Composable
private fun RemoteRow(icon:Mark?,name:String,sub:String,detail:String="",action:()->Unit) {
    Row(Modifier.fillMaxWidth().clip(ToolShape).background(Glass).border(1.dp,Hairline,ToolShape)
        .clickable(role=Role.Button,onClick=action).padding(16.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        if(icon!=null) Glyph(icon,24.dp,Gold)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            Text(name,color=Ink,fontSize=16.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(sub.isNotBlank()) Text(sub,color=Muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if(detail.isNotEmpty()) Text(detail,fontSize=13.sp,color=GoldText)
        Glyph(Mark.RIGHT,16.dp,Muted)
    }
}
