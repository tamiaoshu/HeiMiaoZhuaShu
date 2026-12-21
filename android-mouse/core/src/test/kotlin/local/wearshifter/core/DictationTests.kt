package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class DictationTests {
    @Test fun liveRecognitionIsIsolatedFromThePreviousImeEvenWhileBluetoothIsBusy() {
        val sync = VoiceSync(20)
        fun send(): EventMessage.Voice = checkNotNull(sync.next()).also { sync.submitted(it) }
        fun ack() = send().also { sync.acknowledge(it) }
        assertEquals(VoiceWire.START, ack().op)
        sync.update("键盘内容")
        val first = send()
        sync.confirmWhenDrained()
        assertTrue(sync.separate())
        sync.update("听")
        sync.acknowledge(first)
        assertEquals(0x18, ack().op)
        val seal = send()
        assertEquals(VoiceWire.SEAL, seal.op)
        sync.update("听错")
        sync.acknowledge(seal)
        assertEquals(VoiceWire.fragments(0, "听错", 20).single(), ack())
        sync.update("听写")
        assertEquals(VoiceWire.fragments(1, "写", 20).single(), ack())
        sync.update("") // 上滑取消只删除本轮
        assertEquals(VoiceWire.fragments(2, "", 20).single(), ack())
        assertEquals(4, sync.acknowledgedCharacters)
        assertNull(sync.next())
    }

    @Test fun cancelledWhileSplitSendsOnlyOneRetractionThenEnds() {
        val sync = VoiceSync(20)
        fun send(): EventMessage.Voice = checkNotNull(sync.next()).also { sync.submitted(it) }
        sync.acknowledge(send())
        sync.update("一二三四五六")
        val start = send()
        sync.update("")
        sync.finishWhenDrained()
        sync.acknowledge(start)
        sync.acknowledge(send())
        val cancel = send()
        assertEquals(VoiceWire.fragments(6, "", 20).single(), cancel)
        sync.acknowledge(cancel)
        assertEquals(VoiceSync.Effect.CLOSED, sync.acknowledge(send()))
    }

    @Test fun visibleTextFollowsInsertionMovementAndUndoWithoutGuessingOldMacText() {
        val base = VoiceDraft().replace("甲👩‍💻乙").seal()
        assertEquals(-2, base.distanceTo(1))
        val moved = base.key(VoiceWire.LEFT).key(VoiceWire.LEFT)
        assertEquals("甲", moved.before)
        assertEquals(2, moved.distanceTo(moved.text.length))
        val speech = moved.replace("新").replace("新增")
        assertEquals("甲新增👩‍💻乙", speech.text)
        assertEquals(base.text, speech.undo().text)
        val erased = base.key(VoiceWire.BACKSPACE).key(VoiceWire.BACKSPACE)
        assertEquals("甲", erased.text)
        assertEquals(base.text, erased.undo().text)
        assertFalse(VoiceDraft().key(VoiceWire.BACKSPACE).canUndo)
        assertEquals("", base.key(VoiceWire.RIGHT).text)
    }

    @Test fun tapLocksHoldEndsAndSwipeOverridesTime() {
        assertEquals(TalkAction.LOCK, TalkGesture.release(TalkAction.HOLD, 90))
        assertEquals(TalkAction.FINISH, TalkGesture.release(TalkAction.HOLD, 600))
        assertEquals(TalkAction.LOCK, TalkGesture.release(TalkGesture.drag(86f, -6f), 800))
        assertEquals(TalkAction.CANCEL, TalkGesture.release(TalkGesture.drag(5f, -100f), 100))
    }
}
