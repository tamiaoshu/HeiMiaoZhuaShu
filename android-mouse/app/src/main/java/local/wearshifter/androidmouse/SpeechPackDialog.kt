package local.wearshifter.androidmouse

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.io.IOException

@Composable
internal fun SpeechPackDialog(dismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var percent by remember { mutableIntStateOf(-1) }
    var problem by remember { mutableStateOf<String?>(null) }
    val loading = percent >= 0
    fun prepare(uri: Uri?) {
        if (percent >= 0) return
        percent = 0
        problem = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val report: (Int) -> Unit = { value ->
                        ensureActive()
                        scope.launch { percent = value }
                    }
                    if (uri == null) SpeechPack.download(context,report)
                    else (context.contentResolver.openInputStream(uri) ?: throw IOException()).use {
                        SpeechPack.install(context,it,report)
                    }
                }
                dismiss()
                Toast.makeText(context,"语音包已就绪，重新按住说话即可",Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                percent = -1
                problem = if (uri == null) "下载未完成，请检查网络，或导入本地模型文件。"
                    else "导入失败，请选择原始的 model.int8.onnx 文件，并检查剩余空间。"
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) prepare(uri)
    }
    AlertDialog(onDismissRequest=dismiss, title={ Text("离线语音包") },
        text={ Text(if (loading) "正在准备语音包  $percent%" else problem ?:
            "首次听写需下载约 228 MiB，建议连接 Wi-Fi。也可导入本地文件。以后在手机上离线识别，更新应用时会保留。") },
        confirmButton={ if (!loading) TextButton(onClick={prepare(null)}) { Text("下载语音包") } },
        dismissButton={
            if (!loading) TextButton(onClick={picker.launch("*/*")}) { Text("导入文件") }
            TextButton(onClick=dismiss) { Text(if (loading) "取消" else "稍后") }
        })
}
