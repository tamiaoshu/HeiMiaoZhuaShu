package local.wearshifter.androidmouse

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.*
import local.wearshifter.core.*
import java.io.File
import kotlin.coroutines.resume

private fun readPhoto(context:Context,uri:Uri):Bitmap {
    val resolver=context.contentResolver
    if(Build.VERSION.SDK_INT>=28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver,uri)) { decoder,info,_ ->
            val size=info.size
            val scale=maxOf(1.0,maxOf(size.width,size.height)/1700.0)
            decoder.setTargetSize((size.width/scale).toInt().coerceAtLeast(1),(size.height/scale).toInt().coerceAtLeast(1))
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
    val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opts) }
    while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize.coerceAtLeast(1)>1800) opts.inSampleSize=opts.inSampleSize.coerceAtLeast(1)*2
    opts.inJustDecodeBounds=false
    return requireNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opts) })
}

private suspend fun readLabel(image:Bitmap):String=suspendCancellableCoroutine { result ->
    val reader=TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    try {
        reader.process(InputImage.fromBitmap(image,0)).addOnCompleteListener { task ->
            reader.close()
            if(result.isActive) result.resume(if(task.isSuccessful) task.result.text else "")
        }
    } catch(e:Exception) {
        reader.close()
        if(result.isActive) result.resume("")
    }
}

private fun layoutHint(image:Bitmap):Boolean {
    val scale=maxOf(1.0,maxOf(image.width,image.height)/640.0)
    val thumb=Bitmap.createScaledBitmap(image,(image.width/scale).toInt().coerceAtLeast(1),(image.height/scale).toInt().coerceAtLeast(1),true)
    val pixels=IntArray(thumb.width*thumb.height)
    thumb.getPixels(pixels,0,thumb.width,0,0,thumb.width,thumb.height)
    return RemoteLayout.resemblesSkyworth(thumb.width,thumb.height,pixels)
}

internal class PhotoState {
    var shot by mutableStateOf<PhotoObservation?>(null)
    var kind by mutableStateOf<ApplianceType?>(null)
    var search by mutableStateOf("")
    var mine by mutableStateOf(false)
    var message by mutableStateOf("")
    var reference by mutableStateOf<RemoteSample?>(null)
    var keep by mutableStateOf(true)
    var manual by mutableStateOf(false)
    fun clear(type:ApplianceType?=null) {
        shot=null;kind=type;search="";mine=false;message="";reference=null;keep=true;manual=false
    }
}

private fun category(code:String)=ApplianceType.entries.firstOrNull { it.code==code } ?: ApplianceType.OTHER

// “相似设备”截图的中间卡片包含实物，顶部、页码和底部按键会干扰匹配。
// 只对文字明确证实的结果页提取卡片，不对普通遥控器实拍照做固定裁剪。
private fun handset(image:Bitmap,text:String):Bitmap {
    if(image.height<image.width*1.6 || !text.contains("相似") ||
        !(text.contains("测试按键") || text.contains("遥控器")) || !text.contains("ID",ignoreCase=true)) return image
    val w=image.width
    val h=image.height
    return Bitmap.createBitmap(image,(w*.23).toInt(),(h*.23).toInt(),(w*.54).toInt(),(h*.46).toInt())
}

private suspend fun inspectPhoto(context:Context,uri:Uri,encoder:RemoteEncoder):PhotoObservation {
    val photo=readPhoto(context,uri)
    val text=readLabel(photo)
    val remote=handset(photo,text)
    return PhotoObservation(remote,text,layoutHint(remote),encoder.encode(remote))
}

@Composable
internal fun MatchPhoto(profiles:List<IrProfile>, book:SampleBook, session:PhotoState, vivo:(()->Unit)?,
    choose:(List<IrProfile>)->Unit,manual:(ApplianceType)->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var fileName by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<RemoteSample?>(null) }
    val gallery by produceState<RemoteGallery?>(null,refresh,profiles) { value=book.read(profiles) }
    val album=gallery
    val photo=session.shot
    val currentType=session.kind
    val filter=session.search
    val mine=session.mine
    val folder=File(context.cacheDir,"remote-photo")
    val uiState=rememberLazyGridState()
    fun fileUri(file:File)=FileProvider.getUriForFile(context,context.packageName+".remotephotos",file)
    fun analyze(uri:Uri,tmp:File?=null) {
        loading="正在本机比对外观和型号…"
        session.message=""
        scope.launch {
            try {
                session.shot=withContext(Dispatchers.IO) { RemoteEncoder(context).use { inspectPhoto(context,uri,it) } }
                session.mine=false
                session.search=""
                session.reference=null
                session.keep=true
            } catch(e:CancellationException) { throw e }
              catch(_:Exception) { session.message="读取照片失败，请换一张清晰的正面照。" }
            finally { tmp?.delete();loading="" }
        }
    }
    val camera=rememberLauncherForActivityResult(TakePicture()) { ok ->
        if(fileName.isNotBlank()) {
            val file=File(folder,fileName)
            fileName=""
            if(ok && file.length()>0) analyze(fileUri(file),file) else file.delete()
        }
    }
    val picker=rememberLauncherForActivityResult(PickVisualMedia()) { uri -> if(uri!=null) analyze(uri) }
    val bulk=rememberLauncherForActivityResult(PickMultipleVisualMedia(50)) { uris ->
        if(uris.isEmpty() || album==null) return@rememberLauncherForActivityResult
        val forced=currentType?.code
        scope.launch {
            var added=0
            var duplicates=0
            var skipped=0
            loading="正在整理照片…"
            try {
                withContext(Dispatchers.IO) {
                    RemoteEncoder(context).use { encoder ->
                        for((i,uri) in uris.withIndex()) {
                            ensureActive()
                            withContext(Dispatchers.Main) { loading="正在收录 "+(i+1)+" / "+uris.size }
                            try {
                                val obs=inspectPhoto(context,uri,encoder)
                                val kind=forced ?: album.likelyType(obs.text,obs.layout)
                                val lead=album.recognize(obs.text,obs.layout,obs.vector,kind)
                                    .firstOrNull { it.options.isNotEmpty() && (it.sample==null || it.score>=1.0) }
                                val match=lead?.options?.firstOrNull()
                                val code=kind ?: match?.type ?: "other"
                                val name=match?.brand ?: "待选品牌"
                                val id=Regex("(?i)ID[：: ]*([0-9]{2,10})").find(obs.text)?.groupValues?.get(1)
                                val label=if(id!=null) "vivo "+id else lead?.sample?.model ?: ("导入照片 "+(i+1))
                                if(book.keep(obs,code,name,label,suggestion=match?.id.orEmpty())) added++ else duplicates++
                            } catch(e:CancellationException) { throw e }
                              catch(_:Exception) { skipped++ }
                        }
                    }
                }
                session.clear()
                session.mine=true
                session.message="收录 $added 张，重复 $duplicates 张，未读取 $skipped 张"
                refresh++
            } catch(e:CancellationException) { throw e }
              catch(_:Exception) { session.message="导入未完成，请重试。";refresh++ }
            finally { loading="" }
        }
    }

    val types=remember(profiles) { ApplianceType.entries.filter { kind -> profiles.any { it.type==kind.code } } }
    var picking by remember { mutableStateOf(false) }
    fun start(s:RemoteSample?,options:List<IrProfile>) {
        session.reference=s
        if(options.isNotEmpty()) choose(options)
        else if(s!=null && s.type!="other") manual(category(s.type))
        else picking=true
    }
    val found by produceState<List<PhotoChoice>?>(null,album,photo,currentType) {
        value=null
        if(album!=null && photo!=null) value=withContext(Dispatchers.Default) {
            album.recognize(photo.text,photo.layout,photo.vector,currentType?.code)
        }
    }
    val displayed=remember(album,filter,currentType,mine) {
        val q=IrProfile.normalize(filter)
        album?.pictures.orEmpty().filter { s ->
            (!mine || s.personal) && (currentType==null || currentType.code==s.type) &&
                (q.isEmpty() || q in s.key+s.modelKey ||
                    q in IrProfile.normalize(album?.preferred(s)?.chineseName.orEmpty()+s.model))
        }
    }
    LaunchedEffect(filter,currentType,mine,photo,refresh) { uiState.scrollToItem(0) }
    val ready=loading.isEmpty() && album!=null
    val request=PickVisualMediaRequest(PickVisualMedia.ImageOnly)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Button(onClick={
            try {
                folder.mkdirs()
                val file=File.createTempFile("remote-",".jpg",folder)
                fileName=file.name
                camera.launch(fileUri(file))
            } catch(_:Exception) {
                if(fileName.isNotBlank()) File(folder,fileName).delete()
                fileName=""
                session.message="相机不可用，请从相册选择。"
            }
        },enabled=ready,modifier=Modifier.weight(1f),contentPadding=PaddingValues(6.dp)) { Text("拍照") }
        OutlinedButton(onClick={
            try { picker.launch(request) } catch(_:Exception) { session.message="相册不可用，请尝试拍照。" }
        },enabled=ready,modifier=Modifier.weight(1f),contentPadding=PaddingValues(6.dp)) { Text("相册") }
        OutlinedButton(onClick={
            try { bulk.launch(request) } catch(_:Exception) { session.message="无法打开相册，请尝试选择单张。" }
        },enabled=ready,modifier=Modifier.weight(1.2f),contentPadding=PaddingValues(6.dp)) { Text("批量导入") }
    }
    if(loading.isNotEmpty() || album==null) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=12.dp))
        Text(loading.ifEmpty { "正在打开图库…" },color=Muted)
        return
    }
    if(session.message.isNotBlank()) Text(session.message,color=GoldText,fontSize=13.sp)
    if(photo==null) {
        Text("拍遥控器正面或选识别截图。批量导入最多 50 张，保存在本机。",color=Muted,fontSize=13.sp,
            modifier=Modifier.padding(vertical=6.dp))
        OutlinedTextField(filter,{session.search=it.take(80)},Modifier.fillMaxWidth(),singleLine=true,
            shape=ToolShape,placeholder={Text("在图库搜索品牌或型号")},
            trailingIcon={if(filter.isNotEmpty()) TextButton(onClick={session.search=""}) { Text("清空") }})
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(selected=!mine,onClick={session.mine=false},label={Text("全部图库 "+album.pictures.size)})
            FilterChip(selected=mine,onClick={session.mine=true},label={Text("我的 "+album.pictures.count { it.personal })})
            Spacer(Modifier.weight(1f))
            if(vivo!=null) TextButton(onClick=vivo,contentPadding=PaddingValues(horizontal=4.dp)) { Text("vivo 遥控") }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(top=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Image(photo.image.asImageBitmap(),"当前照片",Modifier.size(52.dp).clip(ToolShape).background(Color.White),contentScale=ContentScale.Fit)
            Column(Modifier.weight(1f).padding(start=10.dp)) {
                Text(if(found==null) "正在比对…" else "相似遥控器 "+found.orEmpty().size,color=Ink,fontWeight=FontWeight.SemiBold)
                Text("选择后试键，确认设备有反应再保存",color=Muted,fontSize=12.sp)
            }
            TextButton(onClick={session.clear(currentType)}) { Text("回图库") }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Checkbox(session.keep,onCheckedChange={session.keep=it},modifier=Modifier.size(38.dp))
            Text("保存时记住这张照片",color=Ink,fontSize=14.sp,modifier=Modifier.weight(1f).clickable { session.keep=!session.keep })
            TextButton(onClick={session.reference=null;picking=true}) { Text("手动匹配") }
        }
    }
    LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        item { FilterChip(selected=currentType==null,onClick={session.kind=null},label={Text("全部类别")}) }
        items(types.size) { i ->
            val kind=types[i]
            FilterChip(selected=currentType==kind,onClick={session.kind=kind},label={Text(kind.title)})
        }
    }
    if(photo!=null && found==null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if(if(photo==null) displayed.isEmpty() else found.isNullOrEmpty()) {
        Column(Modifier.fillMaxWidth().padding(top=28.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Text(when {
                photo!=null -> "没有可靠的外观匹配，试试拍背面的型号"
                mine && album.pictures.none { it.personal } -> "导入照片或试键保存后，照片会出现在这里"
                else -> "图库中没有符合条件的照片"
            },color=Muted,fontSize=14.sp)
            TextButton(onClick={session.reference=null;picking=true}) { Text("按品牌或型号查找码库") }
            if(vivo!=null) TextButton(onClick=vivo) { Text("打开 vivo 智能遥控") }
        }
    } else LazyVerticalGrid(columns=GridCells.Fixed(2),state=uiState,modifier=Modifier.fillMaxSize(),
        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp),
        contentPadding=PaddingValues(top=8.dp,bottom=20.dp)) {
        val matches=found.orEmpty()
        items(if(photo==null) displayed.size else matches.size,
            key={ i -> if(photo==null) displayed[i].file else "match:"+i+":"+matches[i].sample?.file }) { i ->
            val result=if(photo==null) null else matches[i]
            val s=if(photo==null) displayed[i] else result?.sample
            val exact=s?.let(album::preferred)
            val primary=exact ?: result?.options?.firstOrNull()
            val kind=category(s?.type ?: primary?.type.orEmpty())
            val name=primary?.chineseName ?: s?.brand.orEmpty()
            val subtitle=s?.model ?: primary?.modelText.orEmpty()
            val reason=result?.reason ?: when {
                s?.personal==true && s.profileId.isBlank() && exact!=null -> "推荐方案 · 待试键"
                s?.profileId.isNullOrBlank() -> "参考图 · 手动匹配"
                s?.personal==true -> "已记住 · 可试键"
                else -> "选中并测试按键"
            }
            Column(Modifier.clip(ToolShape).background(Glass).border(1.dp,Hairline,ToolShape)
                .clickable(role=Role.Button) { start(s,result?.options ?: s?.let(album::options).orEmpty()) }
                .padding(9.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                val thumbnail by produceState<Bitmap?>(null,s?.file) {
                    value=null
                    if(s!=null) value=withContext(Dispatchers.IO) { book.thumbnail(s) }
                }
                val image=thumbnail
                Box(Modifier.fillMaxWidth().height(155.dp).clip(ToolShape).background(if(image!=null) Color.White else SheetColor),
                    contentAlignment=Alignment.Center) {
                    if(image!=null) Image(image.asImageBitmap(),null,Modifier.fillMaxSize().padding(5.dp),contentScale=ContentScale.Fit)
                    else Glyph(kind.icon,54.dp,Gold)
                }
                Text(name+" · "+kind.title,color=Ink,fontSize=15.sp,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold)
                Text(subtitle.ifBlank { "按品牌匹配" },color=Muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(reason,color=GoldText,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(s!=null && s.personal && photo==null) Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick={session.reference=s;picking=true},contentPadding=PaddingValues(3.dp)) { Text("选类别") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick={deleting=s},contentPadding=PaddingValues(3.dp)) { Text("移除") }
                }
            }
        }
    }
    if(picking) AlertDialog(onDismissRequest={picking=false},title={Text("选择设备类别")},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            types.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth()) {
                    pair.forEach { kind -> TextButton(onClick={picking=false;manual(kind)},modifier=Modifier.weight(1f)) { Text(kind.title) } }
                }
            }
        }},confirmButton={TextButton(onClick={picking=false}) { Text("取消") }})
    deleting?.let { target ->
        AlertDialog(onDismissRequest={deleting=null},title={Text("移除此照片？")},
            text={Text("同时清除这张照片的匹配记忆，已保存的遥控器和相册原图会保留。")},
            confirmButton={TextButton(onClick={
                deleting=null
                scope.launch {
                    withContext(Dispatchers.IO) { book.forget(target.file) }
                    session.message="已移除照片"
                    refresh++
                }
            }) { Text("确认移除") }},dismissButton={TextButton(onClick={deleting=null}) { Text("取消") }})
    }
}
