package local.wearshifter.core

import java.util.regex.Pattern

/** 仅保存本次从手机输入的可见片段。Mac 既有内容始终不会被当成可自动改写的文字。 */
data class VoiceDraft(
    val before: String = "",
    val live: String = "",
    val after: String = "",
    private val removed: String = ""
) {
    val text get() = before + live + after
    val cursor get() = before.length + live.length
    val canUndo get() = live.isNotEmpty() || removed.isNotEmpty()

    fun replace(text: String) = copy(live = text, removed = "")
    fun seal() = VoiceDraft(before + live, after = after)
    fun undo() = replace(removed)

    fun key(op: Int, count: Int = 1): VoiceDraft {
        if (op == VoiceWire.SELECT_ALL) return VoiceDraft()
        require(count in 1..VoiceWire.MAX_REPEAT)
        // 一帧最多跨 12 个完整字形，批量退格保持可撤销，不切开表情。
        val left = before + live
        val right = op == VoiceWire.RIGHT
        val value = if (right) after else left
        val matcher = grapheme.matcher(value)
        if (right) {
            repeat(count) { if (!matcher.find()) return VoiceDraft() }
            return VoiceDraft(left + value.substring(0, matcher.end()), after = value.substring(matcher.end()))
        }
        require(op == VoiceWire.LEFT || op == VoiceWire.BACKSPACE)
        val ends = IntArray(count)
        var size = 0
        while (matcher.find()) { ends[size++ % count] = matcher.start() }
        if (size < count) return if (op == VoiceWire.LEFT) VoiceDraft() else VoiceDraft(after = after)
        val cut = ends[size % count]
        val part = left.substring(cut)
        return if (op == VoiceWire.LEFT) VoiceDraft(left.substring(0, cut), after = part + after)
        else VoiceDraft(left.substring(0, cut), after = after, removed = part + removed)
    }

    /** 点击文字时，先把 UTF-16 偏移吸附到完整字形，再换算成左右方向键次数。 */
    fun distanceTo(offset: Int): Int {
        val position = offset.coerceIn(0, text.length)
        val matcher = grapheme.matcher(text)
        var distance = 0
        while (matcher.find()) {
            if (matcher.end() in (cursor + 1)..position) distance++
            if (matcher.end() in (position + 1)..cursor) distance--
        }
        return distance
    }

    private companion object { val grapheme: Pattern = Pattern.compile("\\X") }
}

enum class TalkAction { HOLD, CANCEL, LOCK, FINISH }

object TalkGesture {
    fun drag(xDp: Float, yDp: Float) = when {
        yDp < -55f && -yDp > xDp -> TalkAction.CANCEL
        xDp > 64f -> TalkAction.LOCK
        else -> TalkAction.HOLD
    }

    fun release(action: TalkAction, durationMs: Long) = when {
        action != TalkAction.HOLD -> action
        durationMs < 250 -> TalkAction.LOCK
        else -> TalkAction.FINISH
    }
}
