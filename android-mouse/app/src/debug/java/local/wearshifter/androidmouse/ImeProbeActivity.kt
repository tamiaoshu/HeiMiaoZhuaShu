package local.wearshifter.androidmouse

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.AtomicFile
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.io.File
import java.io.IOException

class ImeProbeActivity : ComponentActivity() {
    private enum class Sample(val fileName: String, val label: String) {
        CHINESE("chinese", "1. 纯中文"),
        MIXED("mixed", "2. 中英混合"),
        REVISION("revision", "3. 中途改口")
    }

    private val keyboard by lazy { getSystemService(InputMethodManager::class.java) }
    private lateinit var editor: EditText
    private lateinit var status: TextView
    private lateinit var finishButton: Button
    private val sampleButtons = mutableListOf<Button>()
    private var active: Capture? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < 34) {
            finish()
            return
        }
        showProbe()
    }

    @RequiresApi(34)
    private fun showProbe() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val inset = (16 * resources.displayMetrics.density).toInt()
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
        }
        scroll.addView(content)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(inset + bars.left, inset + bars.top, inset + bars.right, inset + maxOf(bars.bottom, ime.bottom))
            insets
        }
        fun label(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            content.addView(this)
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            text = value
            setOnClickListener { action() }
            content.addView(this)
        }
        label("H0：输入法验证", 22f)
        label("选择豆包键盘。每次先点下方样本，再按豆包的语音键说话。说完等文字稳定；用返回键收起键盘，再点保存。请使用测试句。", 15f)
        button("选择键盘") { keyboard.showInputMethodPicker() }
        editor = object : EditText(this) {
            override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
                val connection = super.onCreateInputConnection(outAttrs) ?: return null
                val capture = active ?: return connection
                val number = ++capture.connections
                capture.record("onCreateInputConnection", number, SystemClock.elapsedRealtimeNanos(), fields(
                    "inputType" to outAttrs.inputType, "imeOptions" to outAttrs.imeOptions,
                    "initialSelStart" to outAttrs.initialSelStart, "initialSelEnd" to outAttrs.initialSelEnd
                ))
                return ProbeInputConnection(connection, this) { method, time, arguments, result, state ->
                    if (active === capture) capture.record(method, number, time, arguments, result, state)
                }
            }
        }.apply {
            hint = "先选样本，再用豆包语音输入"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = android.view.Gravity.TOP
            minLines = 2
            maxLines = 4
            isEnabled = false
            content.addView(this)
        }
        Sample.entries.forEach { sample -> sampleButtons += button(sample.label) { startCapture(sample) } }
        finishButton = button("保存本段") { finishCapture("user_saved") }.apply { isEnabled = false }
        status = label("等待选择样本", 15f)
        setContentView(scroll)
        content.requestFocus()
    }

    private fun startCapture(sample: Sample) {
        if (active != null) return
        editor.isEnabled = true
        editor.text.clear()
        val ime = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        active = Capture(sample, ime)
        status.text = getString(R.string.ime_probe_recording, sample.label)
        sampleButtons.forEach { it.isEnabled = false }
        finishButton.isEnabled = true
        editor.requestFocus()
        keyboard.restartInput(editor)
        editor.post { if (active != null) keyboard.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun finishCapture(reason: String) {
        val capture = active ?: return
        capture.record("sampleEnd", null, SystemClock.elapsedRealtimeNanos(), fields("reason" to reason), state = editorState(editor), marker = true)
        active = null
        keyboard.hideSoftInputFromWindow(editor.windowToken, 0)
        editor.clearFocus()
        editor.isEnabled = false
        try {
            val directory = File(filesDir, "ime-probe")
            if (!directory.exists() && !directory.mkdirs()) throw IOException("无法创建日志目录")
            val file = AtomicFile(File(directory, "${capture.sample.fileName}.jsonl"))
            val stream = file.startWrite()
            try {
                stream.write(capture.lines.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8))
                file.finishWrite(stream)
            } catch (failure: IOException) {
                file.failWrite(stream)
                throw failure
            }
            val format = if (reason == "user_saved") R.string.ime_probe_saved else R.string.ime_probe_interrupted
            status.text = getString(format, capture.sample.label, capture.calls, capture.dropped)
        } catch (failure: IOException) {
            status.text = getString(R.string.ime_probe_save_failed, failure.message.orEmpty())
        }
        sampleButtons.forEach { it.isEnabled = true }
        finishButton.isEnabled = false
    }

    override fun onStop() {
        finishCapture("left_foreground")
        super.onStop()
    }

    private class Capture(val sample: Sample, ime: String?) {
        private val started = SystemClock.elapsedRealtimeNanos()
        private val wallMs = System.currentTimeMillis()
        val lines = ArrayList<String>()
        var connections = 0
        var calls = 0
            private set
        var dropped = 0
            private set

        init {
            record("sampleStart", null, started, fields("sample" to sample.fileName, "ime" to ime), marker = true)
        }

        fun record(method: String, connection: Int?, stamp: Long, arguments: JSONObject,
                   result: Boolean? = null, state: JSONObject? = null, marker: Boolean = false) {
            if (!marker) {
                calls++
                if (calls > MAX_CALLS) {
                    dropped++
                    return
                }
            }
            val elapsed = stamp - started
            lines += fields(
                "method" to method, "connection" to connection, "elapsedUs" to elapsed / 1_000,
                "wallMs" to (wallMs + elapsed / 1_000_000), "args" to arguments,
                "result" to result, "state" to state
            ).apply {
                if (method == "sampleEnd") {
                    put("calls", calls)
                    put("dropped", dropped)
                }
            }.toString()
        }
    }

    private companion object { const val MAX_CALLS = 4_000 }
}
