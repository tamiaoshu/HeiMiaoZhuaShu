package local.wearshifter.core

import java.util.regex.Pattern

object VoiceWire {
    const val TYPE = 7
    const val CHARACTERISTIC_UUID = "6E0F6A13-5B1C-4C7E-9B57-3A6C2D8F1A01"
    const val MAX_TEXT_BYTES = 4096
    const val GATT_PACKET_BYTES = 20
    const val EDIT_OVERHEAD = 11
    const val START = 0
    const val SEAL = 1
    const val END = 2
    const val BACKSPACE = 3
    const val LEFT = 4
    const val RIGHT = 5
    // 仅在 Mac 返回 WAIT_FOCUS 后发送，不向旧接收端发送新操作。
    const val CHECK_FOCUS = 6
    const val SELECT_ALL = 7
    const val SEND = 8
    const val MAX_REPEAT = 12
    const val WAIT_FOCUS = 10
    const val FIRST = 4
    const val LAST = 8

    // RFCOMM 的 0 表示成功，1 和未知值仍按连接错误处理。BLE 沿用通用拒绝码。
    fun rejectionHint(status: Int, windows: Boolean): String? = when {
        !windows -> rejectionHint(status)
        status == 6 -> "请在 Windows 的灵匣鼠标里打开「接收语音和键盘输入」。"
        status == 7 -> "Windows 无法向这个窗口输入，请切换到普通权限的应用。"
        else -> rejectionHint(status)?.replace("Mac", "Windows")
    }

    fun rejectionHint(status: Int): String? = when (status) {
        2 -> "本次输入已停止，请在 Mac 输入框点一下后重试。"
        3 -> "请先在 Mac 输入框点一下，看到光标后再输入。"
        4 -> "选区已变化，请确认要修改的文字。"
        5 -> "密码框不接收远程输入，请切换到普通输入框。"
        6 -> "请在 Mac 菜单栏打开「接收语音输入」。"
        7 -> "请在 Mac 的辅助功能中允许 WatchMouse。"
        8 -> "Mac 输入位置已变化，请确认光标后继续。"
        9 -> "Mac 未确认上次编辑，请核对文字后继续。"
        else -> null
    }

    fun valid(payload: List<Byte>): Boolean {
        val mode = payload.firstOrNull()?.toInt() ?: return false
        if (mode in BACKSPACE..RIGHT && payload.size == 2) return payload[1].toInt() in 2..MAX_REPEAT
        if (mode in START..SEND) return payload.size == 1
        if (mode and 0xf3 != 0x10 || payload.size !in 3..(ClassicWire.MAX_LENGTH - 9)) return false
        val first = mode and FIRST != 0
        val last = mode and LAST != 0
        val deletes = (payload[1].toInt() and 255) or ((payload[2].toInt() and 255) shl 8)
        return deletes <= MAX_TEXT_BYTES && (first || deletes == 0) && (payload.size > 3 || (first && last && deletes > 0))
    }

    fun control(op: Int, count: Int = 1): EventMessage.Voice {
        require(count == 1 || (op in BACKSPACE..RIGHT && count in 2..MAX_REPEAT))
        return EventMessage.Voice(if (count == 1) listOf(op.toByte()) else listOf(op.toByte(), count.toByte()))
    }

    // 蓝牙每轮只保持一个在途按键。加速靠增大本轮步数，不在松手后补发积压的按键。
    fun repeatCount(heldMillis: Long): Int = when {
        heldMillis < 750 -> 1
        heldMillis < 1300 -> 2
        heldMillis < 1900 -> 4
        heldMillis < 2700 -> 8
        else -> MAX_REPEAT
    }

    fun fragments(deletes: Int, text: String, packetBytes: Int): List<EventMessage.Voice> {
        require(deletes in 0..MAX_TEXT_BYTES)
        val maximum = packetBytes - EDIT_OVERHEAD
        require(maximum in 1..(ClassicWire.MAX_LENGTH - 1 - EDIT_OVERHEAD))
        val bytes = text.toByteArray()
        require(bytes.size <= MAX_TEXT_BYTES && (deletes > 0 || bytes.isNotEmpty()))
        val count = maxOf(1, (bytes.size + maximum - 1) / maximum)
        return List(count) { index ->
            val first = index == 0
            val last = index == count - 1
            val mode = 0x10 or (if (first) FIRST else 0) or (if (last) LAST else 0)
            val removed = if (first) deletes else 0
            EventMessage.Voice(listOf(mode.toByte(), removed.toByte(), (removed shr 8).toByte()) +
                bytes.copyOfRange(index * maximum, minOf((index + 1) * maximum, bytes.size)).toList())
        }
    }
}

data class VoiceDifference(val deletes: Int, val insertion: String) {
    companion object {
        private val grapheme = Pattern.compile("\\X")
        fun count(value: String): Int {
            val matcher = grapheme.matcher(value)
            var size = 0
            while (matcher.find()) size++
            return size
        }

        fun between(previous: String, current: String): VoiceDifference {
            val old = grapheme.matcher(previous)
            val new = grapheme.matcher(current)
            var prefix = 0
            while (old.find() && new.find() && old.group() == new.group()) prefix = new.end()
            return VoiceDifference(count(previous.substring(prefix)), current.substring(prefix))
        }
    }
}

class VoiceSync(private val packetBytes: Int) {
    enum class Effect { NONE, CLEAR_EDITOR, CLOSED }
    var macChat = false
        private set
    private var committedDuringOpen = false

    // 只认本次 START/CHECK_FOCUS 对应的附加提示。它不是确认，必须继续等原序号。
    fun acceptChatHint(event: EventPacket, sequence: Int, status: Int): Boolean {
        if (!opening || !framePending || paused || status != 0x44 || sequence != (event.sequence xor 0x8000) ||
            event.message != sent?.frame || sent?.frame?.op !in listOf(VoiceWire.START, VoiceWire.CHECK_FOCUS)) return false
        macChat = true
        if (committedDuringOpen) confirmWhenDrained()
        else if (!finishing && latest.isNotEmpty()) composing = true
        return true
    }

    // 输入法可能在 Mac 焦点确认回包之前就已选字，不能丢掉这一次提交。
    fun commitForMacChat(): Boolean {
        if (!macChat) {
            if (opening) committedDuringOpen = true
            return false
        }
        if (latest.isEmpty() || finishing || paused) return false
        // 选字后立刻冻结这一个词。前一帧的确认未返回时，新拼音只能修改下一段。
        if (enqueueBoundary(VoiceWire.SEAL)) return true
        // 队列暂满时保留原编辑区，已有文字仍会在队列排空后确认。
        confirmWhenDrained()
        return false
    }
    private var confirmed = ""
    private var latest = ""
    private var opening = true
    private var focusChecks = 0
    // 等待中保留最新快照和手动编辑边界。任何正文和按键都不允许重投。
    fun checkFocusAgain(): Boolean {
        if (paused || !opening || !framePending || sent?.frame?.op !in listOf(VoiceWire.START, VoiceWire.CHECK_FOCUS) || focusChecks >= 20) return false
        focusChecks++
        framePending = false
        sent = null
        return true
    }
    private var terminal: Int? = null
    private val finishing get() = terminal != null
    private var closed = false
    private var sealRequested = false
    private var composing = false
    private var paused = false
    private var awaitingSeal = ""
    // 手机预览独立于投递。暂停后没有一帧会自动补投，仍允许收完本轮听写。
    fun pauseDelivery() { paused = true }
    val retryText: String get() = if (paused) awaitingSeal + keys.joinToString("") { it.before } + latest else ""
    val canRetry: Boolean get() = paused && keys.all { it.op == VoiceWire.SEAL } &&
        retryText.toByteArray().size <= VoiceWire.MAX_TEXT_BYTES

    private var framePending = false
    private var committedCount = 0
    // 手动按键是编辑边界，按键前后两段不能合并成一次输入法纠错。
    private data class Key(val before: String, val op: Int, val count: Int)
    private val keys = ArrayDeque<Key>()
    private data class Edit(val text: String, val fragments: List<EventMessage.Voice>, var index: Int = 0)
    private data class Step(val frame: EventMessage.Voice, val edit: Edit? = null, val boundary: Boolean = false)
    private var edit: Edit? = null
    private var offered: Step? = null
    private var sent: Step? = null
    val acknowledgedCharacters: Int get() = committedCount + VoiceDifference.count(confirmed)

    fun update(text: String, defer: Boolean = false): Boolean {
        if (finishing || latest == text) return false
        require(text.toByteArray().size <= VoiceWire.MAX_TEXT_BYTES)
        latest = text
        committedDuringOpen = false
        composing = defer
        sealRequested = false
        return true
    }

    // 自绘聊天框可能无法撤回中间结果。在松手或输入法确认后才投递整段。
    fun confirmWhenDrained() { composing = false; sealRequested = true }
    fun finishWhenDrained(send: Boolean = false) {
        composing = false
        if (!finishing) terminal = if (send) VoiceWire.SEND else VoiceWire.END
    }

    // 长按跳过忙碌的时隙，避免松手后继续移动或删除。
    val canRepeatKey: Boolean
        get() = !paused && !opening && !finishing && !framePending && keys.isEmpty() && edit == null && confirmed == latest

    fun pressKey(op: Int, count: Int = 1): Boolean {
        require(op in VoiceWire.BACKSPACE..VoiceWire.RIGHT || op == VoiceWire.SELECT_ALL)
        require(count in 1..VoiceWire.MAX_REPEAT && (count == 1 || op != VoiceWire.SELECT_ALL))
        return enqueueBoundary(op, count)
    }

    // 切换识别来源时立即冻结先前的目标，不能等发完才清空新的识别快照。
    fun separate(): Boolean = latest.isEmpty() || enqueueBoundary(VoiceWire.SEAL)

    private fun enqueueBoundary(op: Int, count: Int = 1): Boolean {
        if (paused || finishing || keys.size >= InputTuning.OUTBOX_CAPACITY) return false
        keys.addLast(Key(latest, op, count))
        latest = ""
        committedDuringOpen = false
        composing = false
        sealRequested = false
        return true
    }

    fun next(): EventMessage.Voice? {
        if (paused || framePending || closed || (composing && !opening && keys.isEmpty() && edit == null)) return null
        val key = keys.firstOrNull()
        val target = key?.before ?: latest
        val change = edit ?: if (!opening && confirmed != target) {
            val difference = VoiceDifference.between(confirmed, target)
            Edit(target, VoiceWire.fragments(difference.deletes, difference.insertion, packetBytes))
        } else null
        offered = when {
            opening -> Step(VoiceWire.control(if (focusChecks == 0) VoiceWire.START else VoiceWire.CHECK_FOCUS))
            change != null -> Step(change.fragments[change.index], change)
            key != null -> Step(VoiceWire.control(key.op, key.count), boundary = true)
            finishing -> Step(VoiceWire.control(checkNotNull(terminal)))
            sealRequested && confirmed.isNotEmpty() -> Step(VoiceWire.control(VoiceWire.SEAL))
            else -> null
        }
        return offered?.frame
    }

    fun submitted(frame: EventMessage.Voice): Effect {
        val step = checkNotNull(offered)
        check(!framePending && step.frame == frame)
        sent = step
        offered = null
        framePending = true
        if (step.edit != null) edit = step.edit
        if (frame.op != VoiceWire.SEAL || step.boundary) return Effect.NONE
        awaitingSeal = confirmed
        committedCount += VoiceDifference.count(confirmed)
        confirmed = ""
        latest = ""
        sealRequested = false
        return Effect.CLEAR_EDITOR
    }

    fun acknowledge(frame: EventMessage.Voice): Effect {
        val step = checkNotNull(sent)
        check(framePending && step.frame == frame)
        sent = null
        framePending = false
        if (frame.op == VoiceWire.SEAL) awaitingSeal = ""
        if (frame.op == VoiceWire.START || frame.op == VoiceWire.CHECK_FOCUS) opening = false
        if (step.boundary) {
            check(keys.removeFirst().op == frame.op)
            committedCount += VoiceDifference.count(confirmed)
            confirmed = ""
        }
        step.edit?.let { change ->
            change.index++
            if (change.index == change.fragments.size) {
                confirmed = change.text
                edit = null
            }
        }
        closed = frame.op == VoiceWire.END || frame.op == VoiceWire.SEND
        return if (closed) Effect.CLOSED else Effect.NONE
    }
}
