package local.wearshifter.androidmouse

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import local.wearshifter.core.VerifiedModel

/** 精简包只把大模型留在应用的持久私有目录，词表及检测器仍随包更新。 */
internal object SpeechPack {
    private const val SIZE = 239233841L
    private const val SHA = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
    private const val URL_MODEL = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/model.int8.onnx"
    @Volatile private var checked: Boolean? = null
    private fun model(context: Context) = File(context.noBackupFilesDir, "sensevoice-c71f0ce0.onnx")
    fun present(context: Context) = !BuildConfig.EXTERNAL_SPEECH ||
        (checked != false && model(context).length() == SIZE)

    // 首次载入在解码线程校验一次，避免让 UI 线程读取整个文件。
    @Synchronized fun paths(context: Context): Pair<String,String> {
        if (!BuildConfig.EXTERNAL_SPEECH) return "asr/model.int8.onnx" to "asr/tokens.txt"
        val file = model(context)
        if (checked == null) checked = VerifiedModel(file, SIZE, SHA).valid()
        if (checked != true || file.length() != SIZE) throw IOException("请先准备离线语音包")
        val tokens = File(context.noBackupFilesDir, "sensevoice-tokens.txt")
        context.assets.open("asr/tokens.txt").use { src -> tokens.outputStream().use { src.copyTo(it) } }
        return file.absolutePath to tokens.absolutePath
    }

    fun install(context: Context, input: InputStream, progress: (Int) -> Unit) {
        VerifiedModel(model(context), SIZE, SHA).install(input, progress)
        checked = true
    }

    // 仅在用户主动点下载后访问固定版本。没有模型也能正常使用触控板和键盘。
    fun download(context: Context, progress: (Int) -> Unit) {
        val link = URL(URL_MODEL).openConnection() as HttpsURLConnection
        try {
            link.connectTimeout = 15000
            link.readTimeout = 30000
            if (link.responseCode != 200 || link.url.protocol != "https") throw IOException("无法取得语音包")
            link.inputStream.use { install(context, it, progress) }
        } finally { link.disconnect() }
    }
}
