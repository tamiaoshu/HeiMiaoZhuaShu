package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class EventCodecTests {
    @Test fun sharedSwiftKotlinGoldenVectors() {
        val text = requireNotNull(javaClass.getResourceAsStream("/event-vectors.tsv")).bufferedReader().readText()
        val rows = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.toList()
        assertEquals(32, rows.size)
        for (line in rows) {
            val c = line.split('\t')
            val bytes = c[1].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val message = when (c[2]) {
                "1" -> EventMessage.Button(PointerButton.entries.first { it.wire == c[5].toInt() }, ButtonPhase.entries.first { it.wire == c[6].toInt() })
                "2", "6" -> EventMessage.Scroll(c[5].toInt(), c[6].toInt(), c[2] == "6")
                "4" -> EventMessage.Pointer(c[5].toFloat(), c[6].toFloat())
                "5" -> EventMessage.Action(DesktopAction.entries.first { it.wire == c[5].toInt() })
                else -> EventMessage.Control(ControlCommand.entries.first { it.wire == c[5].toInt() })
            }
            val expected = EventPacket(c[3].toInt(), c[4].toLong(), message)
            assertArrayEquals(c[0], bytes, expected.encoded())
            assertEquals(c[0], expected, EventPacket.decode(bytes))
            assertEquals(c[2] != "2" && c[2] != "4" && c[2] != "6", expected.requiresResponse)
            assertTrue(bytes.size <= 20)
        }
    }
    @Test fun malformedFramesAreRejected() {
        val valid = EventPacket(1,2,EventMessage.Button(PointerButton.LEFT,ButtonPhase.DOWN)).encoded()
        assertNull(EventPacket.decode(valid.dropLast(1).toByteArray()))
        assertNull(EventPacket.decode(valid + byteArrayOf(0)))
        listOf(0 to 2,1 to 99,8 to 0,9 to 2).forEach { (index,value) -> assertNull(EventPacket.decode(valid.clone().apply { this[index] = value.toByte() })) }
        val unknown = EventPacket(0,0,EventMessage.Control(ControlCommand.HELLO)).encoded().apply { this[8] = 99 }
        assertNull(EventPacket.decode(unknown))
    }
}

class EventDeliveryTests {
    @Test fun reliableEventsRemainFifoAndScrollDoesNotWaitForResponses() {
        val outbox=EventOutbox()
        val down=EventMessage.Button(PointerButton.LEFT,ButtonPhase.DOWN)
        val up=EventMessage.Button(PointerButton.LEFT,ButtonPhase.UP)
        outbox.enqueue(down); outbox.enqueue(up); outbox.addScroll(-12.0)
        val a=requireNotNull(outbox.next(1)); assertEquals(down,a.message); assertTrue(a.requiresResponse); outbox.committed(a)
        val b=requireNotNull(outbox.next(2)); assertEquals(up,b.message); assertEquals(1,b.sequence); outbox.committed(b)
        val c=requireNotNull(outbox.next(3)); assertEquals(EventMessage.Scroll(-12),c.message); assertFalse(c.requiresResponse); outbox.committed(c)
        assertNull(outbox.next(4))
    }
    @Test fun rejectedWriteKeepsScrollAndSequence() {
        val outbox=EventOutbox(); outbox.addScroll(10.0)
        assertEquals(0,requireNotNull(outbox.next(0)).sequence) // 未提交，模拟 API BUSY。
        outbox.addScroll(20.0)
        val packet=requireNotNull(outbox.next(1)); assertEquals(EventMessage.Scroll(30),packet.message); assertEquals(0,packet.sequence)
        outbox.committed(packet); assertNull(outbox.next(2))
    }
    @Test fun fractionalAndLargeScrollIsConserved() {
        val outbox=EventOutbox(); repeat(100) { outbox.addScroll(0.25) }
        val packet=requireNotNull(outbox.next(1)); assertEquals(EventMessage.Scroll(25),packet.message); outbox.committed(packet)
        outbox.addScroll(3_000_000_000.0)
        val first=requireNotNull(outbox.next(2)); outbox.committed(first)
        val second=requireNotNull(outbox.next(3)); outbox.committed(second)
        assertEquals(3_000_000_000L,(first.message as EventMessage.Scroll).delta.toLong()+(second.message as EventMessage.Scroll).delta)
        assertNull(outbox.next(4))
    }
    @Test fun failedAsynchronousScrollIsRestored() {
        val outbox=EventOutbox(); outbox.addScroll(-120.0)
        val failed=requireNotNull(outbox.next(0)); outbox.committed(failed); outbox.addScroll(5.0); outbox.restoreUnreliable(failed)
        assertEquals(EventMessage.Scroll(-115),requireNotNull(outbox.next(1)).message)
    }
    @Test fun pauseAndBackgroundDiscardQueuedDownsAndScrolling() {
        for(command in listOf(ControlCommand.PAUSE,ControlCommand.DISCONNECT)) {
            val outbox=EventOutbox(); outbox.enqueue(EventMessage.Button(PointerButton.LEFT,ButtonPhase.DOWN)); outbox.addScroll(45.0)
            outbox.safetyStop(command)
            val packet=requireNotNull(outbox.next(1)); assertEquals(EventMessage.Control(command),packet.message)
            outbox.committed(packet); assertNull(outbox.next(2))
        }
    }
    @Test fun reconnectDropsOldEventsAndRestartsEventSequence() {
        val outbox=EventOutbox(); outbox.enqueue(EventMessage.Button(PointerButton.LEFT,ButtonPhase.DOWN))
        outbox.committed(requireNotNull(outbox.next(1))); outbox.enqueue(EventMessage.Button(PointerButton.RIGHT,ButtonPhase.DOWN))
        outbox.reset(); outbox.enqueue(EventMessage.Control(ControlCommand.HELLO))
        val hello=requireNotNull(outbox.next(2)); assertEquals(0,hello.sequence); assertEquals(EventMessage.Control(ControlCommand.HELLO),hello.message)
        outbox.committed(hello); assertNull(outbox.next(3))
    }
    @Test fun pausedHeartbeatsAreCoalescedAndReliableQueueIsBounded() {
        val outbox=EventOutbox(2)
        repeat(20) { assertTrue(outbox.enqueue(EventMessage.Control(ControlCommand.HEARTBEAT_PAUSED))) }
        outbox.committed(requireNotNull(outbox.next(1))); assertNull(outbox.next(2))
        assertTrue(outbox.enqueue(EventMessage.Button(PointerButton.LEFT,ButtonPhase.DOWN)))
        assertTrue(outbox.enqueue(EventMessage.Button(PointerButton.LEFT,ButtonPhase.UP)))
        assertFalse(outbox.enqueue(EventMessage.Button(PointerButton.RIGHT,ButtonPhase.DOWN)))
    }
    @Test fun eventSequenceWrapsIndependentlyOfMotion() {
        val outbox=EventOutbox()
        for(index in 0..65_536) {
            outbox.enqueue(EventMessage.Control(ControlCommand.HEARTBEAT_PAUSED))
            val packet=requireNotNull(outbox.next(index.toLong()))
            assertEquals(index and 0xffff,packet.sequence); outbox.committed(packet)
        }
        val stream=PhoneMotionStream(); stream.add(0.0,Vector3.ZERO,v(0,-1,0)); stream.add(.01,Vector3.ZERO,v(0,-1,0))
        assertEquals(0,requireNotNull(stream.takePacketIfReady(true)).sequence)
    }
}

class ButtonAndGuardTests {
    @Test fun physicalVolumeStepsRepeatOnlyWhileControllingAndStaySeparateFromClicks() {
        val keys=VolumeKeys()
        fun key(code:Int, time:Long, repeat:Int=0, mode:VolumeKeyMode=VolumeKeyMode.COMPUTER, down:Boolean=true) =
            keys.handle(code,down,repeat,time,mode)
        assertEquals(VolumeKeyMode.COMPUTER,VolumeKeyMode.restored(null))
        assertEquals(VolumeKeyMode.PHONE,VolumeKeyMode.restored("PHONE"))
        assertEquals(VolumeKeys.Action.SYSTEM,key(4,1))
        assertEquals(VolumeKeys.Action.LOUDER,key(24,10))
        assertEquals(VolumeKeys.Action.CONSUMED,key(24,52,1))
        assertEquals(VolumeKeys.Action.LOUDER,key(24,121,2))
        assertEquals(VolumeKeys.Action.CONSUMED,key(24,125,down=false))
        assertEquals(VolumeKeys.Action.QUIETER,key(25,200))
        keys.cancel()
        assertEquals(VolumeKeys.Action.CONSUMED,key(25,400,1))
        assertEquals(VolumeKeys.Action.CONSUMED,key(25,450,down=false))
        assertEquals(VolumeKeys.Action.SYSTEM,key(24,500,mode=VolumeKeyMode.PHONE))
        assertEquals(VolumeKeys.Action.SYSTEM,key(24,600,1))
        assertEquals(VolumeKeys.Action.SYSTEM,key(24,650,down=false))
        assertEquals(VolumeKeys.Action.MOUSE_DOWN,key(25,700,mode=VolumeKeyMode.MOUSE))
        assertEquals(VolumeKeys.Action.CONSUMED,key(25,850,1,VolumeKeyMode.MOUSE))
        assertEquals(VolumeKeys.Action.MOUSE_UP,key(25,900,mode=VolumeKeyMode.MOUSE,down=false))
    }

    @Test fun volumeMatchesMacWireAndDoesNotReplayAfterPause() {
        val hello=EventPacket(0x5752,0,EventMessage.Control(ControlCommand.HELLO))
        assertTrue(ClassicWire.volumeMarker(hello,0x5756,0x4e))
        assertFalse(ClassicWire.volumeMarker(hello,0x5756,0x57))
        val q=EventOutbox()
        for ((command,code) in listOf(ControlCommand.VOLUME_UP to 8,ControlCommand.VOLUME_DOWN to 9)) {
            val msg=EventMessage.Control(command)
            val packet=EventPacket(code-5,code-5L,msg)
            val bytes=byteArrayOf(1,3,(code-5).toByte(),0,(code-5).toByte(),0,0,0,code.toByte())
            assertArrayEquals(bytes,packet.encoded())
            assertEquals(packet,EventPacket.decode(bytes))
            assertTrue(packet.requiresResponse)
            assertFalse(ClassicWire.volumeMarker(packet,0x5756,0x4e))
            assertTrue(q.canRepeatVolume())
            assertTrue(q.enqueue(msg))
            assertFalse(q.canRepeatVolume())
            q.safetyStop(ControlCommand.PAUSE)
            val pause=q.next(12)!!
            assertEquals(EventMessage.Control(ControlCommand.PAUSE),pause.message)
            q.committed(pause)
            assertNull(q.next(13))
        }
    }

    @Test fun screenAndVolumeOwnersDoNotReleaseEachOther() {
        val state=ButtonOwnership()
        assertTrue(state.press(PointerButton.LEFT,"touch:left"))
        assertFalse(state.press(PointerButton.LEFT,"volume:25"))
        assertFalse(state.release(PointerButton.LEFT,"touch:left"))
        assertEquals(setOf(PointerButton.LEFT),state.pressed)
        assertTrue(state.release(PointerButton.LEFT,"volume:25")); assertTrue(state.pressed.isEmpty())
    }
    @Test fun volumeMappingRepeatAndSwitchOffReleaseOnlyVolumeOwners() {
        assertEquals(PointerButton.LEFT,InputTuning.volumeButton(25)); assertEquals(PointerButton.RIGHT,InputTuning.volumeButton(24)); assertNull(InputTuning.volumeButton(4))
        val state=ButtonOwnership(); assertTrue(state.press(PointerButton.LEFT,"volume:25")); assertFalse(state.press(PointerButton.LEFT,"volume:25"))
        state.press(PointerButton.RIGHT,"touch:right")
        assertEquals(setOf(PointerButton.LEFT),state.releasePrefix("volume:")); assertEquals(setOf(PointerButton.RIGHT),state.pressed)
        state.clear(); assertFalse(state.release(PointerButton.RIGHT,"touch:right"))
    }
    private fun sample(ms:Long)=TimedMotion(ms*1_000_000,v(0,-1,0),v(0,-1,0))
    @Test fun normalMotionWaitsForPreClickWindow() {
        val guard=ClickMotionGuard(100); guard.add(sample(10)); guard.add(sample(20))
        assertTrue(guard.ready(109_000_000).isEmpty())
        assertEquals(listOf(sample(10)),guard.ready(110_000_000))
        assertEquals(listOf(sample(20)),guard.ready(120_000_000))
    }
    @Test fun fastBufferRetainsClickShockProtection() {
        val guard = ClickMotionGuard(100, 12)
        guard.add(sample(100))
        assertTrue(guard.ready(111_000_000).isEmpty())
        assertEquals(listOf(sample(100)), guard.ready(112_000_000))
        guard.add(sample(119))
        guard.press(120_000_000)
        guard.add(sample(200))
        guard.add(sample(221))
        assertEquals(listOf(sample(221)), guard.ready(233_000_000))
    }
    @Test fun pressDropsPreAndPostClickMotion() {
        val guard=ClickMotionGuard(100); guard.add(sample(150)); guard.press(200_000_000)
        guard.add(sample(250)); guard.add(sample(300)); guard.add(sample(301))
        assertTrue(guard.ready(400_000_000).isEmpty())
        assertEquals(listOf(sample(301)),guard.ready(401_000_000))
    }
    @Test fun guardDurationIsConfigurableAndResetDoesNotReplayMotion() {
        val guard=ClickMotionGuard(0); guard.add(sample(1)); assertEquals(listOf(sample(1)),guard.ready(1_000_000))
        guard.add(sample(2)); guard.clear(); assertTrue(guard.ready(5_000_000).isEmpty())
    }
}

class ScrollAxisLockTests {
    @Test fun tapAndSmallJitterProduceNoScroll() {
        val lock = ScrollAxisLock(8f)
        assertNull(lock.move(2f, -3f)); assertNull(lock.move(-1f, 2f)); assertNull(lock.axis)
    }
    @Test fun diagonalDragLocksDominantAxisUntilLift() {
        val horizontal = ScrollAxisLock(8f)
        assertNull(horizontal.move(4f, 2f))
        assertEquals(Pair(6f, 0f), horizontal.move(10f, 8f))
        assertEquals(ScrollAxisLock.Axis.HORIZONTAL, horizontal.axis)
        assertEquals(Pair(-3f, 0f), horizontal.move(-3f, 100f))
        val nextTouch = ScrollAxisLock(8f)
        assertEquals(Pair(0f, -12f), nextTouch.move(10f, -20f))
        assertEquals(Pair(0f, 3f), nextTouch.move(100f, 3f))
    }
    @Test fun equalDiagonalChoosesOnlyVerticalAndInvalidSampleIsIgnored() {
        val lock = ScrollAxisLock(8f)
        assertNull(lock.move(Float.NaN, 100f))
        assertEquals(Pair(0f, 4f), lock.move(12f, 12f))
    }
    @Test fun bothAxesSurviveCongestionFailureAndSafetyStop() {
        val outbox = EventOutbox()
        outbox.addScroll(.5, -1.5); outbox.addScroll(1.0, -10.0)
        val first = requireNotNull(outbox.next(0))
        assertEquals(EventMessage.Scroll(1, -11), first.message)
        // BUSY 时不提交，继续积累；异步失败则归还两个轴。
        outbox.addScroll(2.5, 3.5)
        val accepted = requireNotNull(outbox.next(1))
        assertEquals(EventMessage.Scroll(4, -8), accepted.message)
        outbox.committed(accepted); outbox.restoreUnreliable(accepted)
        assertEquals(accepted.message, requireNotNull(outbox.next(2)).message)
        outbox.safetyStop(ControlCommand.PAUSE)
        outbox.committed(requireNotNull(outbox.next(3))); assertNull(outbox.next(4))
        outbox.addScroll(0.0, 3_000_000_000.0)
        val a = requireNotNull(outbox.next(5)); outbox.committed(a)
        val b = requireNotNull(outbox.next(6)); outbox.committed(b)
        assertEquals(3_000_000_000L, (a.message as EventMessage.Scroll).horizontal.toLong() + (b.message as EventMessage.Scroll).horizontal)
        outbox.addScroll(1.0, 2.0); outbox.reset(); assertNull(outbox.next(7))
    }
    @Test fun legacyVerticalPacketDecodesAndTruncatedNewPacketsAreRejected() {
        val packet = EventPacket(2, 1000, EventMessage.Scroll(-120, 240)).encoded()
        assertEquals(EventMessage.Scroll(-120), EventPacket.decode(packet.copyOf(12))?.message)
        for (size in listOf(8, 11, 13, 14, 15, 17)) assertNull(EventPacket.decode(packet.copyOf(size)))
    }
}
