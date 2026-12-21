package local.wearshifter.androidmouse

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.TextAttribute
import android.widget.EditText

import androidx.annotation.RequiresApi
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color as InkColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.delay
import local.wearshifter.core.*
import kotlin.math.abs
import kotlin.math.min

@Composable
internal fun VoiceKeyboard(controller: MouseController) {
    var keyboardSeen by remember { mutableStateOf(false) }
    val visible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(visible) {
        if (visible) keyboardSeen = true
        else if (keyboardSeen) controller.keyboardHidden()
    }
    AndroidView(
        factory = { context ->
            VoiceEditor(context, controller::voiceTextChanged, controller::keyboardHidden, controller::voiceKey, controller::keyboardCommitted).also { editor ->
                controller.clearVoiceEditor = editor::seal
                editor.requestFocus()
                editor.post { if (controller.state.voiceMode == VoiceMode.KEYBOARD) editor.showKeyboard() }
            }
        },
        onRelease = { editor -> controller.clearVoiceEditor = null; editor.hideKeyboard() },
        modifier = Modifier.size(2.dp)
    )
}

private class VoiceEditor(
    context: Context, changed: (String) -> Unit, private val finish: () -> Unit, private val key: (Int) -> Unit,
    private val committed: () -> Unit
) : EditText(context) {
    private var sealing = false
    // 当前输入法事务结束后再看组字区，兼容直接打字、粘贴及只调用 finishComposingText 的键盘。
    private val checkCommit = Runnable {
        if (!sealing && isAttachedToWindow && text.isNotEmpty() &&
            BaseInputConnection.getComposingSpanStart(text) < 0) committed()
    }
    private fun checkAfterEdit() {
        removeCallbacks(checkCommit)
        post(checkCommit)
    }
    private val keyboard get() = context.getSystemService(InputMethodManager::class.java)

    init {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        isSingleLine = false
        isCursorVisible = false
        setTextColor(Color.TRANSPARENT)
        background = null
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        doAfterTextChanged {
            if (!sealing) {
                changed(it.toString())
                checkAfterEdit()
            }
        }
    }

    fun showKeyboard() {
        if (isAttachedToWindow) {
            requestFocus()
            // 仅用户点键盘时调用。其他模式不会创建输入控件。
            keyboard.showSoftInput(this, 0)
        }
    }

    fun hideKeyboard() { keyboard.hideSoftInputFromWindow(windowToken, 0) }
    fun seal() {
        removeCallbacks(checkCommit)
        if (text.isNullOrEmpty()) return
        sealing = true
        try {
            BaseInputConnection.removeComposingSpans(text)
            text.clear()
        } finally { sealing = false }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DEL && text.isNullOrEmpty() && event.hasNoModifiers()) {
            key(VoiceWire.BACKSPACE)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // 只接管空编辑框上的单次向后删除。组字替换和批量清理不能越过片段边界。
    fun deletePrevious(before: Int, after: Int): Boolean {
        if (before != 1 || after != 0 || !text.isNullOrEmpty() || !isFocused || !isAttachedToWindow) return false
        key(VoiceWire.BACKSPACE)
        return true
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            finish()
        }
        return super.onKeyPreIme(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val target = super.onCreateInputConnection(outAttrs) ?: return null
        return when {
            Build.VERSION.SDK_INT >= 34 -> ReplaceVoiceConnection(target, ::trace, ::deletePrevious)
            Build.VERSION.SDK_INT >= 33 -> NewVoiceConnection(target, ::trace, ::deletePrevious)
            else -> VoiceConnection(target, ::trace, ::deletePrevious)
        }
    }

    private fun trace(method: String) {
        if (!sealing && method in listOf("commitText", "finishComposingText", "replaceText")) checkAfterEdit()
        if (BuildConfig.DEBUG) Log.i(MouseController.TAG, "event=voice-ime method=$method utf16Length=${text.length}")
    }
}

private open class VoiceConnection(target: InputConnection, protected val trace: (String) -> Unit,
                                   private val deletePrevious: (Int, Int) -> Boolean) :
    InputConnectionWrapper(target, false) {
    override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
        super.setComposingText(text, newCursorPosition).also { trace("setComposingText") }
    override fun commitText(text: CharSequence, newCursorPosition: Int) =
        super.commitText(text, newCursorPosition).also { trace("commitText") }
    override fun finishComposingText() = super.finishComposingText().also { trace("finishComposingText") }
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
        deletePrevious(beforeLength, afterLength) || super.deleteSurroundingText(beforeLength, afterLength).also { trace("deleteSurroundingText") }
    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
        deletePrevious(beforeLength, afterLength) || super.deleteSurroundingTextInCodePoints(beforeLength, afterLength).also { trace("deleteSurroundingTextInCodePoints") }
    override fun setComposingRegion(start: Int, end: Int) =
        super.setComposingRegion(start, end).also { trace("setComposingRegion") }
    override fun sendKeyEvent(event: KeyEvent) = super.sendKeyEvent(event).also { trace("sendKeyEvent") }
    override fun commitCorrection(info: android.view.inputmethod.CorrectionInfo) =
        super.commitCorrection(info).also { trace("commitCorrection") }
}

@RequiresApi(33)
private open class NewVoiceConnection(target: InputConnection, trace: (String) -> Unit, deletePrevious: (Int, Int) -> Boolean) :
    VoiceConnection(target, trace, deletePrevious) {
    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
        super.setComposingText(text, newCursorPosition, textAttribute).also { trace("setComposingText") }
    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
        super.commitText(text, newCursorPosition, textAttribute).also { trace("commitText") }
    override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?) =
        super.setComposingRegion(start, end, textAttribute).also { trace("setComposingRegion") }
}

@RequiresApi(34)
private class ReplaceVoiceConnection(target: InputConnection, trace: (String) -> Unit, deletePrevious: (Int, Int) -> Boolean) :
    NewVoiceConnection(target, trace, deletePrevious) {
    override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
        super.replaceText(start, end, text, newCursorPosition, textAttribute).also { trace("replaceText") }
}

@Composable
internal fun ListeningPanel(controller: MouseController, state: MouseState, action: TalkAction) {
    val locked = state.voiceMode == VoiceMode.LOCKED
    val draining = state.voiceMode == VoiceMode.DRAIN
    var elapsed by remember(state.speechStart) { mutableLongStateOf(0L) }
    LaunchedEffect(state.speechStart, draining) {
        while (!draining) {
            elapsed = (android.os.SystemClock.elapsedRealtime() - state.speechStart) / 1000L
            delay(250)
        }
    }
    Column(Modifier.fillMaxSize().clip(PanelShape).background(PadSurface).border(1.dp, Hairline, PanelShape)
        .padding(horizontal = 17.dp, vertical = 19.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.size(7.dp).background(Gold, CircleShape))
            Text(when { draining -> "正在收尾"; locked -> "持续听写"; else -> "正在听写" },
                fontSize = 14.sp, color = Gold)
            Spacer(Modifier.weight(1f))
            Text("%02d:%02d".format(elapsed / 60, elapsed % 60), fontSize = 14.sp, color = Gold)
        }
        SpeechWave(controller.level, Modifier.fillMaxWidth().weight(1f))
        val words = state.draft.live
        val scroll = rememberScrollState()
        LaunchedEffect(words, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
        Box(Modifier.fillMaxWidth().heightIn(min = 73.dp, max = 120.dp), contentAlignment = Alignment.Center) {
            val note = when {
                words.isEmpty() -> if (draining) "正在识别" else "请开始说话"
                !state.preview -> "已识别 ${VoiceDifference.count(words)} 字"
                else -> words
            }
            Text(note, Modifier.fillMaxWidth().verticalScroll(scroll), textAlign = TextAlign.Start, color = Ink,
                fontSize = 23.sp, lineHeight = 37.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            when {
                draining -> Text("正在确认最后几个字", fontSize = 13.sp, color = Muted)
                locked -> {
                    Glyph(Mark.LOCK, 16.dp, Muted)
                    Text("已锁定，点下方结束", fontSize = 13.sp, color = Muted)
                }
                action == TalkAction.CANCEL -> Text("松手取消本次听写", fontSize = 14.sp, color = InkColor(0xffffbcb9))
                action == TalkAction.LOCK -> Text("松手后可继续说话", fontSize = 14.sp, color = Ink)
                state.showHints -> {
                    Glyph(Mark.UP, 16.dp, Muted)
                    Text("上滑取消", fontSize = 13.sp, color = Muted)
                    Box(Modifier.padding(horizontal = 8.dp).size(1.dp, 12.dp).background(Hairline))
                    Glyph(Mark.FORWARD, 16.dp, Muted)
                    Text("右滑锁定", fontSize = 13.sp, color = Muted)
                }
            }
        }
    }
}

@Composable
internal fun DraftPanel(controller: MouseController, state: MouseState) {
    val draft = state.draft
    val compact = state.voiceMode == VoiceMode.KEYBOARD
    Column(Modifier.fillMaxSize().clip(PanelShape).background(PadSurface).border(1.dp, Hairline, PanelShape)
        .padding(horizontal = 9.dp, vertical = if (compact) 4.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!compact) {
                DraftCat()
                Spacer(Modifier.width(6.dp))
            }
            Text(when {
                state.inputProblem != null -> "草稿已保留"
                state.voiceSending -> "正在发送"
                state.voiceFinishing -> "正在完成"
                else -> "本次输入"
            }, Modifier.weight(1f), maxLines = 1, color = Muted, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(if (draft.text.isEmpty()) "仅预览本次输入" else "${VoiceDifference.count(draft.text)} 字",
                color = Muted, fontSize = 13.sp)
        }
        HorizontalDivider(color = Hairline)
        Column(Modifier.fillMaxWidth().weight(1f)) {
            val scroll = rememberScrollState()
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            val draftText = draft.text
            val caret = draft.cursor
            LaunchedEffect(layout, caret, scroll.maxValue) {
                val result = layout ?: return@LaunchedEffect
                val rect = result.getCursorRect(caret.coerceIn(0, result.layoutInput.text.length))
                val bottom = scroll.value + scroll.viewportSize
                if (rect.bottom > bottom) scroll.scrollTo(rect.bottom.toInt() - scroll.viewportSize + 2)
                else if (rect.top < scroll.value) scroll.scrollTo(rect.top.toInt())
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 17.dp, vertical = if (compact) 10.dp else 18.dp)
                .verticalScroll(scroll)) {
                val placeholder = if (compact) "在这里输入文字" else "移动或删除 电脑光标前后的文字"
                Text(draftText.ifEmpty { placeholder },
                    Modifier.fillMaxWidth().drawBehind {
                        val result = layout
                        if (result != null && caret <= result.layoutInput.text.length) {
                            val rect = result.getCursorRect(caret)
                            val x = rect.left.coerceIn(1.dp.toPx(), maxOf(1.dp.toPx(), size.width - 1.dp.toPx()))
                            drawLine(Gold, Offset(x, rect.top + 4.dp.toPx()),
                                Offset(x, rect.bottom - 4.dp.toPx()), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                        }
                    }.pointerInput(draftText) {
                        detectTapGestures { point ->
                            if (draftText.isNotEmpty()) layout?.let { controller.seekVoice(it.getOffsetForPosition(point)) }
                        }
                    }, onTextLayout = { layout = it }, color = if (draftText.isEmpty()) Muted else Ink,
                    fontSize = if (compact) 18.sp else 20.sp, lineHeight = if (compact) 29.sp else 33.sp)
            }
            HorizontalDivider(color = Hairline)
            if (state.inputProblem != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = controller::retryInput, enabled = controller.canRetryInput,
                        shape = ToolShape, colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = OnGold)) {
                        Text(when {
                            !state.connected -> "等待重连"
                            !controller.hasRetryText -> "重新连接输入框"
                            else -> "重新写入"
                        }, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = controller::finishVoice) {
                        Text(if (draft.text.isEmpty()) "关闭" else "放弃草稿", color = Muted)
                    }
                }
            } else Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = controller::finishVoice, enabled = !state.voiceFinishing, shape = ToolShape,
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp)) { Text("完成", color = Gold) }
                Spacer(Modifier.width(6.dp))
                Button(onClick = controller::sendVoice, enabled = state.extendedInput && !state.voiceFinishing && !state.waitingForFocus,
                    shape = ToolShape, colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = OnGold),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.semantics { contentDescription = "发送，按一次电脑回车键" }) {
                    Text("发送", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(5.dp))
                    Text("↵", fontSize = 17.sp)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { controller.voiceKey(VoiceWire.SELECT_ALL) },
                    enabled = state.extendedInput && !state.voiceFinishing && !state.waitingForFocus,
                    modifier = Modifier.semantics { contentDescription = "全选电脑输入框内的文字" }) {
                    Text("全选", color = if (state.extendedInput) Gold else Muted)
                }
                val enabled = draft.canUndo && !state.voiceFinishing
                TextButton(onClick = controller::undoVoice, enabled = enabled, modifier = Modifier.alpha(if (enabled) 1f else .4f)) {
                    Text("撤销", color = Muted)
                }
            }
        }
        if (!compact && state.inputProblem != null) Text("核对电脑里的文字后再重试，不会按回车",
            Modifier.align(Alignment.CenterHorizontally), color = Muted, fontSize = 12.sp)
        else if (!compact && state.showHints) Text(if (state.extendedInput || state.waitingForFocus) "全选后点退格清空，长按退格加速" else "更新电脑接收端后可使用全选和发送",
            Modifier.align(Alignment.CenterHorizontally), color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun RepeatKey(controller: MouseController, op: Int, label: String, mark: Mark, enabled: Boolean) {
    var pressed by remember { mutableStateOf(false) }
    LaunchedEffect(pressed, enabled) {
        if (!pressed || !enabled) return@LaunchedEffect
        val start = android.os.SystemClock.uptimeMillis()
        delay(350)
        while (pressed) {
            val elapsed = android.os.SystemClock.uptimeMillis() - start
            controller.repeatVoiceKey(op, elapsed)
            delay(when { elapsed < 750 -> 95L; elapsed < 1300 -> 54L; else -> 30L })
        }
    }
    Box(Modifier.width(if (op == VoiceWire.BACKSPACE) 58.dp else 49.dp).fillMaxHeight().clip(ToolShape)
        .background(if (pressed) Gold.copy(alpha = .22f) else InkColor.Transparent)
        .semantics {
            role = Role.Button
            contentDescription = label
            if (!enabled) disabled()
            onClick { if (enabled) controller.voiceKey(op); enabled }
        }.pointerInput(enabled) {
            if (enabled) awaitEachGesture {
                awaitFirstDown().consume()
                pressed = true
                controller.voiceKey(op)
                try { waitForUpOrCancellation()?.consume() }
                finally { pressed = false }
            }
        }, contentAlignment = Alignment.Center) {
        Glyph(mark, if (op == VoiceWire.BACKSPACE) 23.dp else 21.dp)
    }
}

@Composable
private fun Ruler(controller: MouseController, enabled: Boolean, modifier: Modifier) {
    var drag by remember { mutableFloatStateOf(0f) }
    Canvas(modifier.fillMaxHeight().clip(ToolShape).semantics {
        contentDescription = "横滑移动光标"
        if (!enabled) disabled()
        customActions = listOf(
            CustomAccessibilityAction("左移") { if (enabled) controller.voiceKey(VoiceWire.LEFT); enabled },
            CustomAccessibilityAction("右移") { if (enabled) controller.voiceKey(VoiceWire.RIGHT); enabled }
        )
    }.pointerInput(enabled) {
        if (enabled) awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            var sent = 0
            try {
                while (true) {
                    val point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!point.pressed || point.isConsumed) break
                    point.consume()
                    drag = point.position.x - down.position.x
                    val distance = (drag / 7.dp.toPx()).toInt().coerceIn(-48, 48)
                    val op = if (distance > sent) VoiceWire.RIGHT else VoiceWire.LEFT
                    repeat(abs(distance - sent)) { controller.voiceKey(op) }
                    sent = distance
                }
            } finally { drag = 0f }
        }
    }) {
        val step = 7.dp.toPx()
        var x = drag % step
        var index = (drag / step).toInt()
        while (x < size.width) {
            val fade = (min(x, size.width - x) / (size.width * .2f)).coerceIn(0f, 1f)
            if (abs(x - center.x) > 4.dp.toPx()) {
                val long = index % 5 == 0
                val height = if (long) 9.dp.toPx() else 5.dp.toPx()
                drawLine(Muted.copy(alpha = fade * if (long) .78f else .48f), Offset(x, center.y - height),
                    Offset(x, center.y + height), 1.4.dp.toPx(), StrokeCap.Round)
            }
            index--
            x += step
        }
        drawLine(Gold, center - Offset(0f, 12.dp.toPx()), center + Offset(0f, 12.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
internal fun VoiceControls(
    controller: MouseController, state: MouseState, gesture: TalkAction,
    updateGesture: (TalkAction) -> Unit, begin: () -> Boolean
) {
    val available = state.connected && state.voiceSupported && state.eventsSupported && !state.switching && !state.voiceFinishing &&
        (state.inputProblem == null || state.dictating || state.voiceMode == VoiceMode.KEYBOARD)
    val locked = state.voiceMode == VoiceMode.LOCKED
    val holding = state.voiceMode == VoiceMode.HOLD
    val draining = state.voiceMode == VoiceMode.DRAIN
    val keyboard = state.voiceMode == VoiceMode.KEYBOARD
    val edit = available && !holding && !draining && state.inputProblem == null
    if (keyboard) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).height(42.dp).alpha(if (edit) 1f else .57f)
            .clip(ToolShape).background(Glass).border(1.dp, Hairline, ToolShape),
            verticalAlignment=Alignment.CenterVertically) {
            RepeatKey(controller, VoiceWire.LEFT, "左移，长按加速", Mark.LEFT, edit)
            Ruler(controller, edit, Modifier.weight(1f))
            RepeatKey(controller, VoiceWire.RIGHT, "右移，长按加速", Mark.RIGHT, edit)
            Box(Modifier.size(44.dp).clip(ToolShape).semantics { contentDescription="跳至末尾" }
                .clickable(enabled=edit,role=Role.Button) { controller.seekVoice(state.draft.text.length) },
                contentAlignment=Alignment.Center) { Glyph(Mark.END,20.dp) }
        }
        Spacer(Modifier.height(6.dp))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).height(if (keyboard) 48.dp else 58.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        RoundAction(when { state.dictating -> Mark.CLOSE; keyboard -> Mark.DOWN; else -> Mark.KEYBOARD },
            when { state.dictating -> "取消听写"; keyboard -> "收起键盘"; else -> "打开键盘" },
            available, active = keyboard) {
            when {
                controller.state.dictating -> controller.cancelDictation()
                keyboard -> controller.keyboardHidden()
                else -> controller.toggleKeyboard()
            }
        }
        TalkButton(controller, state, gesture, updateGesture, available && !draining && (state.inputProblem == null || state.listening), begin, Modifier.weight(1f))
        if (state.dictating) {
            RoundAction(if (holding) Mark.LOCK else Mark.CHECK, if (holding) "锁定听写" else "完成听写",
                enabled=available && !draining,active=true) {
                if (locked) controller.stopDictation() else if (holding) controller.lockDictation()
            }
        } else {
            val canDelete=edit || (state.nativeHid && !state.voiceSupported && state.running && state.connected && !state.switching)
            Box(Modifier.clip(ToolShape).background(Glass).border(1.dp, Hairline, ToolShape).alpha(if (canDelete) 1f else .48f)) {
                RepeatKey(controller, VoiceWire.BACKSPACE, "退格，长按加速删除", Mark.BACKSPACE, canDelete)
            }
        }
    }
}

@Composable
private fun TalkButton(
    controller: MouseController, state: MouseState, gesture: TalkAction,
    updateGesture: (TalkAction) -> Unit, enabled: Boolean, begin: () -> Boolean, modifier: Modifier
) {
    val locked = state.voiceMode == VoiceMode.LOCKED
    val cancel = state.voiceMode == VoiceMode.HOLD && gesture == TalkAction.CANCEL
    val (icon, title) = when {
        state.voiceMode == VoiceMode.DRAIN -> Mark.AUDIO to "正在收尾"
        locked -> Mark.STOP to "结束听写"
        cancel -> Mark.CLOSE to "松开取消"
        state.listening && gesture == TalkAction.LOCK -> Mark.LOCK to "松开锁定"
        state.listening -> Mark.AUDIO to "松开结束"
        else -> Mark.MIC to "按住说话"
    }
    val gradient = when {
        cancel -> Brush.linearGradient(listOf(InkColor(0xfffff1eb), InkColor(0xffffb0aa)))
        state.dictating -> Brush.linearGradient(listOf(InkColor(0xfffad283), InkColor(0xfffea96e)))
        else -> GoldKey
    }
    val color = if (cancel) InkColor(0xff861933) else OnGold
    var buttonOrigin by remember { mutableStateOf(Offset.Zero) }
    Row(modifier.fillMaxHeight().alpha(if (enabled || state.dictating) 1f else .56f)
        .onGloballyPositioned { buttonOrigin = it.positionInWindow() }
        .shadow(4.dp, TalkShape)
        .background(gradient).border(1.dp,
        Brush.verticalGradient(listOf(InkColor(0x88ffffff), InkColor(0x44a46c1b))), TalkShape)
        .semantics(mergeDescendants = true) {
            role = Role.Button
            if (!enabled) disabled()
            onClick(if (locked) "结束听写" else "持续听写") {
                if (enabled) {
                    if (controller.state.listening) controller.stopDictation()
                    else if (begin()) controller.lockDictation()
                }
                enabled
            }
        }.pointerInput(enabled) {
            // 同一节点跨越触控、听写与编辑页面。听写状态变化不重建手势，避免丢失松手。
            if (enabled) awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                if (controller.state.voiceMode == VoiceMode.LOCKED) {
                    controller.stopDictation()
                    return@awaitEachGesture
                }
                // 从键盘切换过来时底栏会下移，应比较手指在窗口中的位置。
                val start = buttonOrigin + down.position
                if (controller.state.dictating || !begin()) return@awaitEachGesture
                var released = false
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed || controller.state.voiceMode != VoiceMode.HOLD) break
                        val delta = buttonOrigin + change.position - start
                        val action = TalkGesture.drag(delta.x / density, delta.y / density)
                        updateGesture(action)
                        change.consume()
                        if (!change.pressed) {
                            released = true
                            when (TalkGesture.release(action, change.uptimeMillis - down.uptimeMillis)) {
                                TalkAction.LOCK -> controller.lockDictation()
                                TalkAction.CANCEL -> controller.cancelDictation()
                                else -> controller.stopDictation()
                            }
                            break
                        }
                    }
                } finally {
                    updateGesture(TalkAction.HOLD)
                    if (!released && controller.state.voiceMode == VoiceMode.HOLD) controller.cancelDictation()
                }
            }
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Glyph(icon, 23.dp, color)
        Spacer(Modifier.width(8.dp))
        Text(title, fontSize = 18.sp, color = color, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
