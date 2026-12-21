package local.wearshifter.androidmouse

import android.Manifest
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.annotation.RequiresPermission
import com.k2fsa.sherpa.onnx.*
import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

private const val RATE = 16000

/** 在同一解码线程复用模型。人声检测与整句识别分开，静音不会提交给识别器猜字。 */
internal class SpeechModel(context: Context) : Closeable {
    private val paths = SpeechPack.paths(context)
    private val engine = OfflineRecognizer(if (BuildConfig.EXTERNAL_SPEECH) null else context.assets, OfflineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80),
        modelConfig = OfflineModelConfig(
            senseVoice = OfflineSenseVoiceModelConfig(paths.first, language = "zh", useInverseTextNormalization = true),
            tokens = paths.second, numThreads = 2
        )
    ))
    private val vad = Vad(context.assets, VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = "asr/silero_vad.onnx", threshold = .47f, minSpeechDuration = .15f,
            minSilenceDuration = .8f, maxSpeechDuration = 10f
        ), sampleRate = RATE
    ))

    private fun decode(audio: FloatArray): String {
        val stream = engine.createStream()
        return try {
            stream.acceptWaveform(audio, RATE)
            engine.decode(stream)
            engine.getResult(stream).text.trim().takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()
        } finally { stream.release() }
    }

    inner class Turn(private val publish: (String) -> Unit) : Closeable {
        // 使用检测器的采样位置，从环形缓冲区取回声母和尾音，长时间听写不积累整段音频。
        private val history = FloatArray(RATE * 16)
        private var end = 0
        private var activeStart = -1
        private var lastEnd = 0
        private var nextPreview = 0
        private var completed = ""
        private var emitted = ""

        init { vad.reset() }

        private fun clip(from: Int, until: Int): FloatArray {
            val start = maxOf(from, lastEnd, end - history.size, 0)
            val length = (minOf(end, until) - start).coerceAtLeast(0)
            val offset = start % history.size
            val first = minOf(length, history.size - offset)
            return FloatArray(length).also {
                history.copyInto(it, 0, offset, offset + first)
                if (length > first) history.copyInto(it, first, 0, length - first)
            }
        }

        private fun show(text: String) {
            if (text != emitted) {
                emitted = text
                publish(text)
            }
        }

        // 检测器按固定帧决定起止，静音长度不同会让同一句在不同位置被切开。
        // 向外多取上下文，再按实际波形去掉安静边缘。首尾都保留 200 毫秒，保护轻声。
        private fun finalAudio(segment: SpeechSegment): FloatArray {
            val margin = RATE / 5
            val audio = clip(segment.start - 2 * margin, segment.start + segment.samples.size + 2 * margin)
            if (audio.isEmpty()) return segment.samples
            val threshold = maxOf(.0001f, audio.maxOf { abs(it) } * .005f)
            val first = audio.indexOfFirst { abs(it) >= threshold }
            if (first < 0) return audio
            val last = audio.indexOfLast { abs(it) >= threshold }
            return audio.copyOfRange(maxOf(0, first - margin), minOf(audio.size, last + 1 + margin))
        }

        private fun completedSegments() {
            while (!vad.empty()) {
                val segment = vad.front()
                vad.pop()
                val until = segment.start + segment.samples.size
                completed += decode(finalAudio(segment))
                show(completed)
                lastEnd = until
                activeStart = -1
            }
        }

        fun feed(samples: FloatArray, preview: Boolean = true) {
            val offset = end % history.size
            val first = minOf(samples.size, history.size - offset)
            samples.copyInto(history, offset, 0, first)
            if (first < samples.size) samples.copyInto(history, 0, first)
            end += samples.size
            vad.acceptWaveform(samples)
            completedSegments()
            if (!vad.isSpeechDetected()) return
            if (activeStart < 0) {
                activeStart = maxOf(lastEnd, end - RATE / 2)
                nextPreview = end + RATE * 2 / 5
            }
            // 语速连续、检测器一直未找到停顿时，仍要限制单次识别的时长。
            if (end - activeStart >= RATE * 14) {
                vad.flush()
                completedSegments()
            } else if (preview && end >= nextPreview) {
                val partial = decode(clip(activeStart, end)).trimEnd('。', '，', '！', '？', '.', ',', '!', '?')
                if (partial.isNotEmpty()) show(completed + partial)
                nextPreview = end + if (end - activeStart < RATE * 5) RATE * 4 / 5 else RATE * 6 / 5
            }
        }

        fun finish() {
            // 松手时补齐检测窗口，再用完整语句收尾，不重发前面已经确定的句子。
            feed(FloatArray(RATE / 4), preview = false)
            vad.flush()
            completedSegments()
        }

        override fun close() { vad.reset() }
    }

    override fun close() { vad.release(); engine.release() }
}

internal interface SpeechInput : Closeable {
    fun prepare()
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start(onLevel: (Float) -> Unit, onWords: (String) -> Unit, onDone: (String?) -> Unit)
    fun stop()
    fun cancel()
}

/** 录音和解码分开，冷启动加载模型时仍可接住首字。音频仅留在有上限的内存队列。 */
internal class OfflineSpeech(private val context: Context) : SpeechInput {
    private val main = Handler(Looper.getMainLooper())
    private val microphone = Executors.newSingleThreadExecutor()
    private val decoder = Executors.newSingleThreadExecutor()
    private var model: SpeechModel? = null
    private var current: Capture? = null

    private class Capture {
        @Volatile var stop = false
        @Volatile var cancelled = false
        @Volatile var finished = false
        @Volatile var error: String? = null
        val audio = ArrayBlockingQueue<FloatArray>(100) // 最长 8 秒
    }

    private fun requireModel() = model ?: SpeechModel(context).also { model = it }
    override fun prepare() {
        if (!SpeechPack.present(context)) return
        decoder.execute {
            try { requireModel() }
            catch (e: Exception) { Log.w(MouseController.TAG, "event=model-load-failed type=${e.javaClass.simpleName}") }
            catch (_: LinkageError) { Log.w(MouseController.TAG, "event=model-unavailable") }
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override fun start(onLevel: (Float) -> Unit, onWords: (String) -> Unit, onDone: (String?) -> Unit) {
        cancel()
        val turn = Capture()
        current = turn
        fun deliver(block: () -> Unit) { main.post { if (current === turn && !turn.cancelled) block() } }
        microphone.execute {
            try {
                if (!turn.stop) record(turn) { level -> deliver { onLevel(level) } }
            } catch (_: SecurityException) {
                turn.error = "请允许使用麦克风后再试"
            } catch (error: Exception) {
                Log.w(MouseController.TAG, "event=mic-failed type=${error.javaClass.simpleName}")
                turn.error = "麦克风不可用，请检查权限和其他录音应用"
            } finally {
                turn.finished = true
            }
        }
        decoder.execute {
            try {
                if (!turn.cancelled) requireModel().Turn { text -> deliver { onWords(text) } }.use { stream ->
                    while (!turn.cancelled && (!turn.finished || turn.audio.isNotEmpty())) {
                        val chunk = turn.audio.poll(60, TimeUnit.MILLISECONDS) ?: continue
                        stream.feed(chunk, preview = !turn.stop && turn.audio.size < 5)
                    }
                    if (!turn.cancelled && turn.error == null) stream.finish()
                }
            } catch (error: Exception) {
                Log.w(MouseController.TAG, "event=decode-failed type=${error.javaClass.simpleName}")
                turn.error = "本地识别出错，请重试或使用键盘"
            } catch (_: LinkageError) {
                turn.error = "当前设备无法加载听写引擎，可使用键盘"
            } finally {
                turn.stop = true
                turn.audio.clear()
                deliver {
                    current = null
                    onDone(turn.error)
                }
            }
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun record(turn: Capture, onLevel: (Float) -> Unit) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val mono = AudioFormat.CHANNEL_IN_MONO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(RATE, mono, pcm)
        check(minimum > 0)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, mono, pcm, maxOf(minimum * 2, RATE))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            if (turn.stop) return
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val buffer = ShortArray(RATE * 80 / 1000)
            while (!turn.stop) {
                val count = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                check(count > 0)
                if (turn.cancelled) break
                var power = 0f
                val floats = FloatArray(count) { i ->
                    val sample = buffer[i] / 32768f
                    power += sample * sample
                    sample
                }
                val db = 20f * log10(sqrt(power / count).coerceAtLeast(0.00001f))
                onLevel(((db + 58f) / 38f).coerceIn(0f, 1f))
                if (!turn.audio.offer(floats)) {
                    turn.error = "识别速度跟不上录音，已保留识别出的文字"
                    break
                }
            }
        } finally {
            try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
            finally { recorder.release() }
        }
    }

    override fun stop() { current?.stop = true }
    override fun cancel() {
        current?.apply { cancelled = true; stop = true; audio.clear() }
        current = null
    }
    override fun close() {
        cancel()
        microphone.shutdown()
        decoder.execute { model?.close(); model = null }
        decoder.shutdown()
    }
}
