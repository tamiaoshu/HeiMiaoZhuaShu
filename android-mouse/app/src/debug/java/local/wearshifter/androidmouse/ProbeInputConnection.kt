package local.wearshifter.androidmouse

import android.graphics.RectF
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.HandwritingGesture
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.PreviewableHandwritingGesture
import android.view.inputmethod.TextAttribute
import android.view.inputmethod.TextBoundsInfoResult
import android.widget.EditText
import androidx.annotation.RequiresApi
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executor
import java.util.function.Consumer
import java.util.function.IntConsumer

@RequiresApi(34)
internal class ProbeInputConnection(
    target: InputConnection,
    private val editor: EditText,
    private val record: (String, Long, JSONObject, Boolean?, JSONObject?) -> Unit
) : InputConnectionWrapper(target, false) {
    private inline fun <Result> call(
        method: String, args: JSONObject = fields(), editing: Boolean = false, invoke: () -> Result
    ): Result {
        val stamp = SystemClock.elapsedRealtimeNanos()
        val result = invoke()
        record(method, stamp, args, result as? Boolean, if (editing) editorState(editor) else null)
        return result
    }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean =
        call("setComposingText", textArgs(text, newCursorPosition), editing = true) { super.setComposingText(text, newCursorPosition) }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        call("setComposingText", textArgs(text, newCursorPosition, textAttribute, true), editing = true) {
            super.setComposingText(text, newCursorPosition, textAttribute)
        }

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean =
        call("commitText", textArgs(text, newCursorPosition), editing = true) { super.commitText(text, newCursorPosition) }

    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        call("commitText", textArgs(text, newCursorPosition, textAttribute, true), editing = true) {
            super.commitText(text, newCursorPosition, textAttribute)
        }

    override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        call("replaceText", textArgs(text, newCursorPosition, textAttribute, true).put("start", start).put("end", end), editing = true) {
            super.replaceText(start, end, text, newCursorPosition, textAttribute)
        }

    override fun setComposingRegion(start: Int, end: Int): Boolean =
        call("setComposingRegion", fields("start" to start, "end" to end), editing = true) { super.setComposingRegion(start, end) }

    override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?): Boolean =
        call("setComposingRegion", fields("start" to start, "end" to end, "textAttribute" to attributeArgs(textAttribute)), editing = true) {
            super.setComposingRegion(start, end, textAttribute)
        }

    override fun finishComposingText(): Boolean = call("finishComposingText", editing = true) { super.finishComposingText() }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        call("deleteSurroundingText", lengths(beforeLength, afterLength), editing = true) { super.deleteSurroundingText(beforeLength, afterLength) }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        call("deleteSurroundingTextInCodePoints", lengths(beforeLength, afterLength), editing = true) {
            super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        }

    override fun sendKeyEvent(event: KeyEvent): Boolean = call("sendKeyEvent", fields(
        "action" to event.action, "keyCode" to event.keyCode, "keyName" to KeyEvent.keyCodeToString(event.keyCode),
        "repeatCount" to event.repeatCount, "metaState" to event.metaState, "flags" to event.flags,
        "scanCode" to event.scanCode, "source" to event.source, "deviceId" to event.deviceId,
        "downTimeMs" to event.downTime, "eventTimeMs" to event.eventTime, "unicodeChar" to event.unicodeChar,
        "event" to event.toString()
    ), editing = true) { super.sendKeyEvent(event) }

    override fun setSelection(start: Int, end: Int): Boolean =
        call("setSelection", fields("start" to start, "end" to end), editing = true) { super.setSelection(start, end) }

    override fun beginBatchEdit(): Boolean = call("beginBatchEdit") { super.beginBatchEdit() }
    override fun endBatchEdit(): Boolean = call("endBatchEdit", editing = true) { super.endBatchEdit() }
    override fun closeConnection() = call("closeConnection", editing = true) { super.closeConnection() }
    override fun getHandler() = call("getHandler") { super.getHandler() }
    override fun takeSnapshot() = call("takeSnapshot") { super.takeSnapshot() }
    override fun performSpellCheck() = call("performSpellCheck") { super.performSpellCheck() }

    override fun getCursorCapsMode(reqModes: Int): Int =
        call("getCursorCapsMode", fields("reqModes" to reqModes)) { super.getCursorCapsMode(reqModes) }

    override fun getTextBeforeCursor(n: Int, flags: Int) =
        call("getTextBeforeCursor", fields("length" to n, "flags" to flags)) { super.getTextBeforeCursor(n, flags) }

    override fun getTextAfterCursor(n: Int, flags: Int) =
        call("getTextAfterCursor", fields("length" to n, "flags" to flags)) { super.getTextAfterCursor(n, flags) }

    override fun getSelectedText(flags: Int) = call("getSelectedText", fields("flags" to flags)) { super.getSelectedText(flags) }

    override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int) =
        call("getSurroundingText", lengths(beforeLength, afterLength).put("flags", flags)) { super.getSurroundingText(beforeLength, afterLength, flags) }

    override fun getExtractedText(request: ExtractedTextRequest, flags: Int) = call("getExtractedText", fields(
        "token" to request.token, "requestFlags" to request.flags, "hintMaxLines" to request.hintMaxLines,
        "hintMaxChars" to request.hintMaxChars, "flags" to flags
    )) { super.getExtractedText(request, flags) }

    override fun commitCompletion(text: CompletionInfo): Boolean = call("commitCompletion", fields(
        "id" to text.id, "position" to text.position, "text" to text.text.toString(), "label" to text.label?.toString()
    ), editing = true) { super.commitCompletion(text) }

    override fun commitCorrection(correctionInfo: CorrectionInfo): Boolean = call("commitCorrection", fields(
        "offset" to correctionInfo.offset, "oldText" to correctionInfo.oldText.toString(), "newText" to correctionInfo.newText.toString()
    ), editing = true) { super.commitCorrection(correctionInfo) }

    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean = call("commitContent", fields(
        "description" to inputContentInfo.description.toString(), "contentScheme" to inputContentInfo.contentUri.scheme,
        "linkScheme" to inputContentInfo.linkUri?.scheme, "flags" to flags, "optionKeys" to bundleKeys(opts)
    ), editing = true) { super.commitContent(inputContentInfo, flags, opts) }

    override fun clearMetaKeyStates(states: Int) = call("clearMetaKeyStates", fields("states" to states)) { super.clearMetaKeyStates(states) }

    override fun performEditorAction(editorAction: Int) =
        call("performEditorAction", fields("action" to editorAction), editing = true) { super.performEditorAction(editorAction) }

    override fun performContextMenuAction(id: Int) =
        call("performContextMenuAction", fields("id" to id), editing = true) { super.performContextMenuAction(id) }

    override fun performPrivateCommand(action: String, data: Bundle?) =
        call("performPrivateCommand", fields("action" to action, "bundleKeys" to bundleKeys(data)), editing = true) { super.performPrivateCommand(action, data) }

    override fun reportFullscreenMode(enabled: Boolean) =
        call("reportFullscreenMode", fields("enabled" to enabled)) { super.reportFullscreenMode(enabled) }

    override fun setImeConsumesInput(imeConsumesInput: Boolean) =
        call("setImeConsumesInput", fields("consumesInput" to imeConsumesInput)) { super.setImeConsumesInput(imeConsumesInput) }

    override fun requestCursorUpdates(cursorUpdateMode: Int) =
        call("requestCursorUpdates", fields("mode" to cursorUpdateMode)) { super.requestCursorUpdates(cursorUpdateMode) }

    override fun requestCursorUpdates(cursorUpdateMode: Int, cursorUpdateFilter: Int) =
        call("requestCursorUpdates", fields("mode" to cursorUpdateMode, "filter" to cursorUpdateFilter)) {
            super.requestCursorUpdates(cursorUpdateMode, cursorUpdateFilter)
        }

    override fun performHandwritingGesture(gesture: HandwritingGesture, executor: Executor?, consumer: IntConsumer?) =
        call("performHandwritingGesture", fields("gestureType" to gesture.javaClass.simpleName,
            "executor" to (executor != null), "consumer" to (consumer != null)), editing = true) {
            super.performHandwritingGesture(gesture, executor, consumer)
        }

    override fun previewHandwritingGesture(gesture: PreviewableHandwritingGesture, cancellationSignal: CancellationSignal?) =
        call("previewHandwritingGesture", fields("gestureType" to gesture.javaClass.simpleName,
            "cancellationSignal" to (cancellationSignal != null))) { super.previewHandwritingGesture(gesture, cancellationSignal) }

    override fun requestTextBoundsInfo(bounds: RectF, executor: Executor, consumer: Consumer<TextBoundsInfoResult>) =
        call("requestTextBoundsInfo", fields("left" to bounds.left, "top" to bounds.top, "right" to bounds.right,
            "bottom" to bounds.bottom)) { super.requestTextBoundsInfo(bounds, executor, consumer) }

    private fun lengths(before: Int, after: Int) = fields("beforeLength" to before, "afterLength" to after)

    private fun textArgs(text: CharSequence, cursor: Int, attribute: TextAttribute? = null, hasAttribute: Boolean = false) =
        fields("text" to text.toString(), "newCursorPosition" to cursor).apply {
            if (hasAttribute) put("textAttribute", attributeArgs(attribute) ?: JSONObject.NULL)
        }

    private fun attributeArgs(attribute: TextAttribute?) = attribute?.let {
        fields("suggestions" to JSONArray(it.textConversionSuggestions), "extraKeys" to JSONArray(it.extras.keySet().sorted()))
    }

    private fun bundleKeys(bundle: Bundle?) = bundle?.let { JSONArray(it.keySet().sorted()) }
}

internal fun fields(vararg entries: Pair<String, Any?>) = JSONObject().apply {
    entries.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}

internal fun editorState(editor: EditText): JSONObject {
    val editable = editor.text
    return fields(
        "text" to editable.toString(), "selectionStart" to editor.selectionStart, "selectionEnd" to editor.selectionEnd,
        "composingStart" to BaseInputConnection.getComposingSpanStart(editable),
        "composingEnd" to BaseInputConnection.getComposingSpanEnd(editable)
    )
}
