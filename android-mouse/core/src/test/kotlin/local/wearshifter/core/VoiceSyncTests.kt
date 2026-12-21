package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class VoiceSyncTests {
    private fun decode(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun vectors() = requireNotNull(javaClass.getResourceAsStream("/voice-vectors.tsv"))
        .bufferedReader().readLines().filterNot { it.isBlank() || it.startsWith("#") }
        .associate { it.split('\t').let { columns -> columns[0] to (decode(columns[1]) to decode(columns[2])) } }

    @Test fun sharedReliableEventAndClassicVectors() {
        for ((label, pair) in vectors()) {
            val expected = EventPacket(4660, 305419896, EventMessage.Voice(pair.first.toList()))
            assertArrayEquals(label, pair.second, expected.encoded())
            assertEquals(label, expected, EventPacket.decode(pair.second))
            assertTrue(expected.requiresResponse)
            val serialized = ClassicFrame(ClassicWire.EVENT, pair.second).encoded()
            assertArrayEquals(pair.second, ClassicDecoder().feed(serialized).single().payload)
        }
    }

    @Test fun multibyteTextCanCrossTheMinimumGattBoundary() {
        val fragments = VoiceWire.fragments(1, "abcdefgh🚀", VoiceWire.GATT_PACKET_BYTES)
        assertEquals(2, fragments.size)
        assertEquals(20, EventPacket(0, 0, fragments.first()).encoded().size)
        val expected = vectors()
        assertEquals(expected.getValue("split-first").first.toList(), fragments[0].payload)
        assertEquals(expected.getValue("split-last").first.toList(), fragments[1].payload)
        assertEquals(listOf(0x14, 0x10, 0x18), VoiceWire.fragments(0, "中".repeat(8), 20).map { it.op })
    }

    @Test fun diffMatchesWholeGraphemesAndReplacesTheRest() {
        assertEquals(VoiceDifference(2, "写 API"), VoiceDifference.between("用 Python：说", "用 Python写 API"))
        assertEquals(VoiceDifference(1, "🚀！"), VoiceDifference.between("好👩‍💻", "好🚀！"))
        assertEquals(VoiceDifference(1, "a\u0301"), VoiceDifference.between("a", "a\u0301"))
        assertEquals(VoiceDifference(2, ""), VoiceDifference.between("🙂中", ""))
    }

    @Test fun acknowledgmentsCoalesceIntoOneLatestSnapshot() {
        val sync = VoiceSync(20)
        roundTrip(sync, VoiceWire.START)
        sync.update("甲乙丙丁")
        val first = send(sync, 0x14)
        sync.update("甲旧")
        sync.update("甲新！")
        assertNull(sync.next())
        sync.acknowledge(first)
        assertEquals(0, sync.acknowledgedCharacters)
        roundTrip(sync, 0x18)
        assertEquals(4, sync.acknowledgedCharacters)
        val change = send(sync, 0x1c)
        assertEquals(VoiceWire.fragments(3, "新！", 20).single(), change)
        sync.acknowledge(change)
        assertEquals(3, sync.acknowledgedCharacters)
        assertNull(sync.next())
    }

    @Test fun sealWaitsForAcknowledgmentAndStartsNewDeleteBaseline() {
        val sync = VoiceSync(63)
        roundTrip(sync, VoiceWire.START)
        sync.update("过往")
        val old = send(sync, 0x1c)
        sync.confirmWhenDrained()
        assertNull(sync.next())
        sync.acknowledge(old)
        val seal = requireNotNull(sync.next())
        assertEquals(VoiceWire.SEAL, seal.op)
        assertEquals(VoiceSync.Effect.CLEAR_EDITOR, sync.submitted(seal))
        sync.update("新")
        sync.acknowledge(seal)
        val next = send(sync, 0x1c)
        assertEquals(VoiceWire.fragments(0, "新", 63).single(), next)
        sync.acknowledge(next)
        assertEquals(3, sync.acknowledgedCharacters)
        sync.finishWhenDrained()
        assertEquals(VoiceSync.Effect.CLOSED, sync.acknowledge(send(sync, VoiceWire.END)))
    }

    @Test fun explicitBackspaceCanCrossSealButEmptyImeUpdateCannot() {
        val sync = VoiceSync(63)
        roundTrip(sync, VoiceWire.START)
        sync.update("旧字")
        roundTrip(sync, 0x1c)
        sync.confirmWhenDrained()
        roundTrip(sync, VoiceWire.SEAL)
        assertFalse(sync.update(""))
        assertNull(sync.next())
        assertTrue(sync.pressKey(VoiceWire.BACKSPACE))
        sync.update("新")
        roundTrip(sync, VoiceWire.BACKSPACE)
        assertEquals(VoiceWire.fragments(0, "新", 63).single(), send(sync, 0x1c))
    }

    @Test fun keysKeepOrderAcrossPendingEditsAndFinish() {
        val sync = VoiceSync(20)
        roundTrip(sync, VoiceWire.START)
        sync.update("一二三四")
        val first = send(sync, 0x14)
        sync.pressKey(VoiceWire.LEFT)
        sync.pressKey(VoiceWire.BACKSPACE)
        sync.pressKey(VoiceWire.BACKSPACE)
        sync.update("甲")
        sync.pressKey(VoiceWire.RIGHT)
        sync.finishWhenDrained()
        assertFalse(sync.pressKey(VoiceWire.BACKSPACE))
        assertNull(sync.next())
        sync.acknowledge(first)
        roundTrip(sync, 0x18)
        roundTrip(sync, VoiceWire.LEFT)
        repeat(2) { roundTrip(sync, VoiceWire.BACKSPACE) }
        val insert = send(sync, 0x1c)
        assertEquals(VoiceWire.fragments(0, "甲", 20).single(), insert)
        sync.acknowledge(insert)
        roundTrip(sync, VoiceWire.RIGHT)
        roundTrip(sync, VoiceWire.END)
    }

    @Test fun heldKeysNeverBuildUpBehindTextOrAnotherKey() {
        val sync = VoiceSync(20)
        assertFalse(sync.canRepeatKey)
        roundTrip(sync, VoiceWire.START)
        sync.update("修订")
        assertFalse(sync.canRepeatKey)
        roundTrip(sync, 0x1c)
        assertTrue(sync.canRepeatKey)
        for (op in listOf(VoiceWire.LEFT, VoiceWire.RIGHT, VoiceWire.BACKSPACE)) {
            assertTrue(sync.pressKey(op))
            assertFalse(sync.canRepeatKey)
            val key = send(sync, op)
            repeat(50) { assertFalse(sync.canRepeatKey) }
            sync.acknowledge(key)
            assertTrue(sync.canRepeatKey)
            assertNull(sync.next())
        }
        sync.finishWhenDrained()
        assertFalse(sync.canRepeatKey)
    }

    @Test fun busyTransportDoesNotFreezeAnUnsentSnapshot() {
        val sync = VoiceSync(63)
        roundTrip(sync, VoiceWire.START)
        sync.update("旧")
        assertEquals(VoiceWire.fragments(0, "旧", 63).single(), sync.next())
        sync.update("新")
        assertEquals(VoiceWire.fragments(0, "新", 63).single(), send(sync, 0x1c))
    }

    @Test fun delayedFocusKeepsOnlyLatestWordsAndPreservesKeyOrder() {
        val sync = VoiceSync(63)
        send(sync, VoiceWire.START)
        sync.update("临时")
        assertNull(sync.next())
        repeat(3) {
            assertTrue(sync.checkFocusAgain())
            assertFalse(sync.checkFocusAgain())
            send(sync, VoiceWire.CHECK_FOCUS)
        }
        sync.update("最终")
        sync.pressKey(VoiceWire.LEFT)
        sync.finishWhenDrained()
        sync.acknowledge(VoiceWire.control(VoiceWire.CHECK_FOCUS))
        val text = send(sync, 0x1c)
        assertEquals(VoiceWire.fragments(0, "最终", 63).single(), text)
        assertFalse(sync.checkFocusAgain())
        sync.acknowledge(text)
        roundTrip(sync, VoiceWire.LEFT)
        roundTrip(sync, VoiceWire.END)
        assertFalse(sync.checkFocusAgain())
    }

    @Test fun focusWaitIsBoundedAndRejectionsAreNotConnectionFailures() {
        val sync = VoiceSync(63)
        send(sync, VoiceWire.START)
        repeat(20) {
            assertTrue(sync.checkFocusAgain())
            send(sync, VoiceWire.CHECK_FOCUS)
        }
        assertFalse(sync.checkFocusAgain())
        assertFalse(VoiceWire.valid(listOf(6, 0)))
        assertEquals(8, (2..9).mapNotNull(VoiceWire::rejectionHint).distinct().size)
        for (status in listOf(0, 1, VoiceWire.WAIT_FOCUS, 255)) assertNull(VoiceWire.rejectionHint(status))
    }

    @Test fun sendDrainsCorrectionsAndKeysThenReturnsExactlyOnce() {
        val sync = VoiceSync(20)
        roundTrip(sync, VoiceWire.START)
        sync.update("已输入")
        val old = send(sync, 0x1c)
        sync.update("已输入全部内容")
        assertTrue(sync.pressKey(VoiceWire.LEFT, 4))
        sync.finishWhenDrained(send = true)
        sync.finishWhenDrained(send = true)
        assertFalse(sync.update("过时的识别结果"))
        assertFalse(sync.pressKey(VoiceWire.BACKSPACE))
        assertNull(sync.next())
        sync.acknowledge(old)
        roundTrip(sync, 0x14)
        roundTrip(sync, 0x18)
        val move = send(sync, VoiceWire.LEFT)
        assertEquals(listOf<Byte>(4, 4), move.payload)
        sync.acknowledge(move)
        val enter = send(sync, VoiceWire.SEND)
        assertNull(sync.next())
        assertEquals(VoiceSync.Effect.CLOSED, sync.acknowledge(enter))
        assertNull(sync.next())
    }

    @Test fun selectAllIsABoundaryAndNormalFinishNeverSends() {
        val sync = VoiceSync(63)
        roundTrip(sync, VoiceWire.START)
        sync.update("曾经的内容")
        assertTrue(sync.pressKey(VoiceWire.SELECT_ALL))
        sync.update("新的")
        sync.finishWhenDrained()
        sync.finishWhenDrained(send = true)
        roundTrip(sync, 0x1c)
        roundTrip(sync, VoiceWire.SELECT_ALL)
        val replace = send(sync, 0x1c)
        assertEquals(VoiceWire.fragments(0, "新的", 63).single(), replace)
        sync.acknowledge(replace)
        roundTrip(sync, VoiceWire.END)
        assertNull(sync.next())
    }

    @Test fun heldKeysAccelerateWithBoundedFramesAndCompleteGraphemes() {
        assertEquals(listOf(1, 2, 4, 8, 12, 12), listOf(350L, 750L, 1300L, 1900L, 2700L, 9000L).map(VoiceWire::repeatCount))
        for (op in listOf(3, 4, 5)) {
            for (n in listOf(0, 1, 13, 255)) assertFalse(VoiceWire.valid(listOf(op.toByte(), n.toByte())))
            assertTrue(VoiceWire.valid(listOf(op.toByte(), 12)))
        }
        assertFalse(VoiceWire.valid(listOf(8, 2)))
        assertFalse(VoiceWire.valid(listOf(7, 2)))
        val base = VoiceDraft().replace("甲乙👩‍💻丙").seal()
        val erased = base.key(VoiceWire.BACKSPACE, 2)
        assertEquals("甲乙", erased.text)
        assertEquals(base.text, erased.undo().text)
        assertEquals(base, base.key(VoiceWire.LEFT, 3).key(VoiceWire.RIGHT, 3))
        assertEquals(VoiceDraft(), base.key(VoiceWire.SELECT_ALL))
    }

    @Test fun macChatCommitsImmediatelyAfterImeButNeverSendsComposingText() {
        val sync = VoiceSync(63)
        val start = send(sync, VoiceWire.START)
        val packet = EventPacket(0xf321, 0, start)
        assertFalse(sync.acceptChatHint(packet, 0xf321, 0x44))
        assertFalse(sync.acceptChatHint(packet, 0x7321, 0))
        assertTrue(sync.acceptChatHint(packet, 0x7321, 0x44))
        assertNull(sync.next())
        sync.acknowledge(start)
        for (word in listOf("你好", "小鼠")) {
            sync.update("ni", defer = sync.macChat)
            assertNull(sync.next())
            sync.update(word, defer = sync.macChat)
            sync.commitForMacChat()
            val text = send(sync, 0x1c)
            assertEquals(VoiceWire.fragments(0, word, 63).single(), text)
            sync.acknowledge(text)
            roundTrip(sync, VoiceWire.SEAL)
            assertNull(sync.next())
        }
        assertFalse(sync.acceptChatHint(packet, 0x7321, 0x44))
    }

    @Test fun macCommittedWordDoesNotWaitForTheNextCompositionDuringAck() {
        val sync = VoiceSync(63)
        val start = send(sync, VoiceWire.START)
        assertTrue(sync.acceptChatHint(EventPacket(1, 0, start), 0x8001, 0x44))
        sync.acknowledge(start)
        sync.update("先", defer = true)
        sync.commitForMacChat()
        val first = send(sync, 0x1c)
        sync.update("hou", defer = true)
        sync.acknowledge(first)
        assertEquals(VoiceWire.SEAL, sync.next()?.op)
        roundTrip(sync, VoiceWire.SEAL)
        assertNull(sync.next())
        sync.update("后", defer = true)
        sync.commitForMacChat()
        val second = send(sync, 0x1c)
        assertEquals(VoiceWire.fragments(0, "后", 63).single(), second)
        sync.acknowledge(second)
        roundTrip(sync, VoiceWire.SEAL)
        assertNull(sync.next())
    }

    @Test fun firstWordBeforeMacReplyAndNativeUndoRemainIndependent() {
        for (chat in listOf(true, false)) {
            val sync = VoiceSync(63)
            val start = send(sync, VoiceWire.START)
            sync.update("甲")
            sync.commitForMacChat()
            if (chat) assertTrue(sync.acceptChatHint(EventPacket(8, 0, start), 0x8008, 0x44))
            sync.acknowledge(start)
            roundTrip(sync, 0x1c)
            if (chat) roundTrip(sync, VoiceWire.SEAL) else {
                assertNull(sync.next())
                sync.update("乙")
                assertEquals(VoiceWire.fragments(1, "乙", 63).single(), send(sync, 0x1c))
            }
        }
    }

    @Test fun windowsSpeechStaysOnPhoneUntilReleaseThenWritesOnlyTheFinalSentence() {
        val sync = VoiceSync(63)
        val start = send(sync, VoiceWire.START)
        sync.update("没有定稿", defer = true)
        sync.acknowledge(start)
        assertNull(sync.next())
        sync.update("最后一句。", defer = true)
        assertNull(sync.next())
        sync.confirmWhenDrained()
        val write = send(sync, 0x1c)
        assertEquals(VoiceWire.fragments(0, "最后一句。", 63).single(), write)
        sync.acknowledge(write)
        roundTrip(sync, VoiceWire.SEAL)
        assertNull(sync.next())
        sync.pauseDelivery()
        assertEquals("", sync.retryText)
    }

    @Test fun windowsFocusTimeoutKeepsTheFinalRecognitionWithoutAnyAutomaticReplay() {
        val sync = VoiceSync(63)
        send(sync, VoiceWire.START)
        sync.update("听到", defer = true)
        repeat(20) {
            assertTrue(sync.checkFocusAgain())
            send(sync, VoiceWire.CHECK_FOCUS)
        }
        assertFalse(sync.checkFocusAgain())
        sync.pauseDelivery()
        sync.update("听到最后一句。", defer = true)
        sync.confirmWhenDrained()
        assertTrue(sync.canRetry)
        assertEquals("听到最后一句。", sync.retryText)
        assertFalse(sync.pressKey(VoiceWire.BACKSPACE))
        assertFalse(sync.canRepeatKey)
        assertNull(sync.next())
    }

    @Test fun windowsSealFailureRetainsOnlyUnconfirmedTextAndNeverReplaysEnter() {
        val sync = VoiceSync(63)
        roundTrip(sync, VoiceWire.START)
        for (text in listOf("已落字", "待核对")) {
            sync.update(text, defer = true)
            sync.confirmWhenDrained()
            roundTrip(sync, 0x1c)
            val seal = send(sync, VoiceWire.SEAL)
            if (text == "已落字") sync.acknowledge(seal)
        }
        sync.finishWhenDrained(send = true)
        sync.pauseDelivery()
        assertNull(sync.next())
        assertTrue(sync.canRetry)
        assertEquals("待核对", sync.retryText)
        val retry = VoiceSync(63)
        retry.update(sync.retryText, defer = true)
        retry.confirmWhenDrained()
        roundTrip(retry, VoiceWire.START)
        roundTrip(retry, 0x1c)
        roundTrip(retry, VoiceWire.SEAL)
        assertNull(retry.next())
    }

    @Test fun windowsComposingRespectsCancelKeyboardBoundaryAndExplicitCompletion() {
        val sync = VoiceSync(63)
        roundTrip(sync, VoiceWire.START)
        sync.update("取消这句", defer = true)
        sync.update("", defer = true)
        assertNull(sync.next())
        sync.update("ni", defer = true)
        sync.update("你", defer = true)
        assertTrue(sync.separate())
        sync.update("后面这句", defer = true)
        assertEquals(VoiceWire.fragments(0,"你",63).single(), sync.next())
        roundTrip(sync, 0x1c)
        roundTrip(sync, VoiceWire.SEAL)
        assertNull(sync.next())
        sync.finishWhenDrained()
        assertEquals(VoiceWire.fragments(0,"后面这句",63).single(), sync.next())
        roundTrip(sync, 0x1c)
        roundTrip(sync, VoiceWire.END)
        assertNull(sync.next())
    }

    @Test fun windowsQueuedEditingCannotBeReplayedIntoAnotherField() {
        val sync = VoiceSync(63)
        roundTrip(sync, VoiceWire.START)
        sync.update("原文", defer = true)
        assertTrue(sync.pressKey(VoiceWire.LEFT))
        sync.update("修改", defer = true)
        sync.pauseDelivery()
        assertFalse(sync.canRetry)
        assertNull(sync.next())
    }

    private fun send(sync: VoiceSync, op: Int): EventMessage.Voice = requireNotNull(sync.next()).also {
        assertEquals(op, it.op)
        sync.submitted(it)
    }

    private fun roundTrip(sync: VoiceSync, op: Int) { sync.acknowledge(send(sync, op)) }
}
