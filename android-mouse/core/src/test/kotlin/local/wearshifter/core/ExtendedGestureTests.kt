package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class ExtendedGestureTests {
    private fun p(id: Long, x: Float, y: Float, down: Boolean = true) = TouchContact(id, x, y, down)
    private fun three(dx: Float = 0f, dy: Float = 0f) = listOf(p(1, dx, dy), p(2, 60f + dx, dy), p(3, 120f + dx, dy))
    private fun two(dx: Float = 0f, spread: Float = 100f) = listOf(p(1, dx - spread / 2, 0f), p(2, dx + spread / 2, 0f))
    @Test fun threeFingerFourDirectionsWorkInBothModesAndOnlyFireOnce() {
        val directions = listOf(Triple(0f, -60f, DesktopAction.MISSION_CONTROL), Triple(0f, 60f, DesktopAction.APP_WINDOWS), Triple(-60f, 0f, DesktopAction.NEXT_SPACE), Triple(60f, 0f, DesktopAction.PREVIOUS_SPACE))
        for (mode in InputMode.entries) for ((x, y, action) in directions) {
            val g = TouchGestures(8f, inputMode = mode)
            g.frame(0, three())
            assertEquals(listOf(GestureAction.Action(action)), g.frame(50, three(x, y)))
            assertTrue(g.frame(100, three(x * 2, y * 2)).isEmpty())
            assertTrue(g.frame(110, listOf(p(1, x, y), p(2, x + 60, y), p(3, x + 120, y, false))).isEmpty())
            assertTrue(g.frame(120, three(x, y)).isEmpty()) // 没全部抬起就重新落第三指，不能再触发。
            g.frame(140, three(x, y).map { it.copy(pressed = false) })
            g.frame(200, three()); assertEquals(listOf(GestureAction.Action(action)), g.frame(250, three(x, y)))
        }
    }
    @Test fun sequentialFingerLandingsCanStartThreeFingerGesture() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p(1, 0f, 0f))); g.frame(10, three().take(2)); g.frame(20, three())
        assertEquals(listOf(GestureAction.Action(DesktopAction.MISSION_CONTROL)), g.frame(60, three(dy = -60f)))
    }
    @Test fun pinchCrossesOneActionPerDistanceStepWithoutRepeatingAtSamePosition() {
        for (mode in InputMode.entries) {
            val g = TouchGestures(8f, inputMode = mode); g.frame(0, two())
            assertTrue(g.frame(20, two(spread = 120f)).isEmpty())
            assertEquals(listOf(GestureAction.Action(DesktopAction.ZOOM_IN), GestureAction.Action(DesktopAction.ZOOM_IN)), g.frame(40, two(spread = 148f)))
            assertTrue(g.frame(60, two(spread = 148f)).isEmpty())
            assertEquals(listOf(GestureAction.Action(DesktopAction.ZOOM_OUT)), g.frame(80, two(spread = 124f)))
            assertTrue(g.frame(100, two(spread = 124f).map { it.copy(pressed = false) }).isEmpty())
        }
    }
    @Test fun twoFingerTranslationScrollsOnlyInTouchpadAndDoesNotZoom() {
        val g = TouchGestures(8f, inputMode = InputMode.TOUCHPAD); g.frame(0, two())
        assertEquals(listOf(GestureAction.Scroll(12f, 0f, true)), g.frame(50, two(dx = 20f)))
        assertEquals(listOf(GestureAction.Scroll(20f, 0f, true)), g.frame(80, two(dx = 40f)))
        assertTrue(g.frame(100, two(dx = 40f).map { it.copy(pressed = false) }).isEmpty())
        val gyro = TouchGestures(8f); gyro.frame(0, two()); assertTrue(gyro.frame(50, two(dx = 20f)).isEmpty())
    }
    @Test fun diagonalTwoFingerScrollDoesNotDoubleAccumulateBeforeAxisLock() {
        val g = TouchGestures(8f, inputMode = InputMode.TOUCHPAD); g.frame(0, two())
        fun diagonal(n: Float) = two(dx = n).map { it.copy(y = n) }
        assertTrue(g.frame(20, diagonal(6f)).isEmpty())
        assertTrue(g.frame(40, diagonal(7f)).isEmpty())
        assertEquals(listOf(GestureAction.Scroll(0f, 1f, true)), g.frame(60, diagonal(9f)))
    }
    @Test fun pinchLocksOutScrollEvenWhenCentroidLaterMoves() {
        val g = TouchGestures(8f, inputMode = InputMode.TOUCHPAD); g.frame(0, two())
        assertEquals(listOf(GestureAction.Action(DesktopAction.ZOOM_IN)), g.frame(40, two(spread = 124f)))
        assertTrue(g.frame(60, two(dx = 100f, spread = 124f)).isEmpty())
    }
    @Test fun rotationAloneDoesNotTriggerAnyAction() {
        val g = TouchGestures(8f, inputMode = InputMode.TOUCHPAD); g.frame(0, two())
        assertTrue(g.frame(50, listOf(p(1, 0f, -50f), p(2, 0f, 50f))).isEmpty())
        assertTrue(g.frame(100, listOf(p(1, 0f, -50f, false), p(2, 0f, 50f, false))).isEmpty())
    }
    @Test fun touchpadSingleSwipeMovesPointerAndNeverScrollsOrClicks() {
        val g = TouchGestures(8f, inputMode = InputMode.TOUCHPAD)
        g.frame(0, listOf(p(1, 0f, 0f)))
        val actions = g.frame(50, listOf(p(1, 20f, 0f)))
        assertEquals(1, actions.size); assertTrue(actions.single() is GestureAction.Pointer)
        assertTrue((actions.single() as GestureAction.Pointer).dx > 0)
        assertTrue(g.frame(80, listOf(p(1, 20f, 0f, false))).isEmpty())
    }
    @Test fun touchpadLongPressThenMoveDragsAndCancelReleases() {
        val g = TouchGestures(8f, inputMode = InputMode.TOUCHPAD)
        g.frame(0, listOf(p(1, 0f, 0f)))
        assertEquals(listOf(GestureAction.Button(PointerButton.LEFT, ButtonPhase.DOWN)), g.advance(300))
        assertTrue(g.frame(340, listOf(p(1, 20f, 0f))).single() is GestureAction.Pointer)
        assertEquals(listOf(GestureAction.Button(PointerButton.LEFT, ButtonPhase.UP)), g.cancel())
        assertTrue(g.advance(1000).isEmpty())
    }
    @Test fun touchpadTapsKeepImmediateLeftAndRightSemantics() {
        val g = TouchGestures(8f, inputMode = InputMode.TOUCHPAD)
        g.frame(0, listOf(p(1, 0f, 0f)))
        assertEquals(listOf(GestureAction.Button(PointerButton.LEFT, ButtonPhase.DOWN), GestureAction.Button(PointerButton.LEFT, ButtonPhase.UP)), g.frame(50, listOf(p(1, 0f, 0f, false))))
        g.frame(100, two()); assertEquals(listOf(GestureAction.Button(PointerButton.RIGHT, ButtonPhase.DOWN), GestureAction.Button(PointerButton.RIGHT, ButtonPhase.UP)), g.frame(140, two().map { it.copy(pressed = false) }))
    }
    @Test fun densityMakesPinchThresholdDeviceIndependent() {
        val g = TouchGestures(24f, density = 3f); g.frame(0, two(spread = 300f))
        assertTrue(g.frame(20, two(spread = 370f)).isEmpty())
        assertEquals(listOf(GestureAction.Action(DesktopAction.ZOOM_IN)), g.frame(40, two(spread = 372f)))
    }
    @Test fun fasterSwipeGetsMorePixelsForSameDistance() {
        val slow = TrackpadAcceleration.map(20f, 0f, 200).first
        val fast = TrackpadAcceleration.map(20f, 0f, 10).first
        assertTrue(fast > slow); assertEquals(0f, TrackpadAcceleration.map(0f, 0f, 0).first)
    }
    @Test fun twoFingerNavigationIsOneActionPerContactInBothModes() {
        for (mode in InputMode.entries) for (direction in listOf(-1f, 1f)) {
            val g = TouchGestures(8f, inputMode = mode); g.frame(0, two())
            assertTrue(g.frame(30, two(dx = 20f * direction)).none { it is GestureAction.Action })
            val action = if (direction < 0) DesktopAction.NAVIGATE_NEXT else DesktopAction.NAVIGATE_PREVIOUS
            assertEquals(listOf(GestureAction.Action(action)), g.frame(60, two(dx = 60f * direction)).filterIsInstance<GestureAction.Action>())
            assertTrue(g.frame(100, two(dx = 180f * direction)).none { it is GestureAction.Action })
            g.frame(120, two(dx = 180f * direction).map { it.copy(pressed = false) })
            g.frame(200, two())
            assertEquals(listOf(GestureAction.Action(action)), g.frame(250, two(dx = 60f * direction)).filterIsInstance<GestureAction.Action>())
        }
    }
    @Test fun verticalTwoFingerScrollAndPinchNeverTriggerNavigation() {
        val g = TouchGestures(8f, inputMode = InputMode.TOUCHPAD); g.frame(0, two())
        val vertical = g.frame(40, two().map { it.copy(y = 100f) })
        assertTrue(vertical.all { it is GestureAction.Scroll })
        g.cancel(); g.frame(100, two())
        assertTrue(g.frame(150, two(spread = 172f)).filterIsInstance<GestureAction.Action>().all { it.action == DesktopAction.ZOOM_IN })
    }
    @Test fun invalidStoredModeFallsBackToGyroscope() {
        assertEquals(InputMode.GYROSCOPE, InputMode.restored(null)); assertEquals(InputMode.GYROSCOPE, InputMode.restored("bad"))
        assertEquals(InputMode.TOUCHPAD, InputMode.restored("TOUCHPAD"))
    }
}

class PointerDeliveryTests {
    @Test fun pointerCongestionMergesAndFailureRestoresBothAxes() {
        val outbox = EventOutbox(); outbox.addPointer(.25, -1.5); outbox.addPointer(.75, 2.0)
        val first = requireNotNull(outbox.next(1)); assertEquals(EventMessage.Pointer(1f, .5f), first.message)
        assertFalse(first.requiresResponse); assertEquals(first, outbox.next(1))
        outbox.committed(first); outbox.addPointer(2.0, 3.0); assertTrue(outbox.restoreUnreliable(first))
        assertEquals(EventMessage.Pointer(3f, 3.5f), outbox.next(2)?.message)
    }
    @Test fun upWaitsForAccumulatedPointerAndNextGestureDoesNotJoinDrag() {
        val outbox = EventOutbox(); outbox.addPointer(10.0, 0.0)
        val up = EventMessage.Button(PointerButton.LEFT, ButtonPhase.UP)
        assertTrue(outbox.enqueue(up)); outbox.addPointer(20.0, 0.0)
        val lastDrag = requireNotNull(outbox.next(1)); assertEquals(EventMessage.Pointer(10f, 0f), lastDrag.message); outbox.committed(lastDrag)
        assertEquals(up, outbox.next(2)?.message); outbox.committed(requireNotNull(outbox.next(2)))
        assertEquals(EventMessage.Pointer(20f, 0f), outbox.next(3)?.message)
    }
    @Test fun failedPointerRetriesBeforeQueuedUpAndSafetyStopDropsEverything() {
        val outbox = EventOutbox(); outbox.addPointer(10.0, 5.0)
        val first = requireNotNull(outbox.next(1)); outbox.committed(first)
        outbox.enqueue(EventMessage.Button(PointerButton.LEFT, ButtonPhase.UP)); assertTrue(outbox.restoreUnreliable(first))
        assertEquals(first.message, outbox.next(2)?.message)
        outbox.safetyStop(ControlCommand.RELEASE_ALL)
        val release = requireNotNull(outbox.next(3)); assertEquals(EventMessage.Control(ControlCommand.RELEASE_ALL), release.message)
        outbox.committed(release); assertNull(outbox.next(4))
    }
    @Test fun actionsUseReliableFifoAndResetPreventsReplay() {
        val outbox = EventOutbox()
        outbox.enqueue(EventMessage.Action(DesktopAction.MISSION_CONTROL)); outbox.enqueue(EventMessage.Action(DesktopAction.ZOOM_IN))
        val first = requireNotNull(outbox.next(0)); assertTrue(first.requiresResponse); outbox.committed(first)
        assertEquals(EventMessage.Action(DesktopAction.ZOOM_IN), outbox.next(1)?.message)
        outbox.reset(); assertNull(outbox.next(2))
    }
    @Test fun oneAndTwoFingerScrollStaySeparateAcrossCongestionAndFailure() {
        val outbox = EventOutbox(); outbox.addScroll(0.0, 10.0); outbox.addScroll(0.0, 20.0, true)
        val one = requireNotNull(outbox.next(0)); assertEquals(EventMessage.Scroll(0, 10), one.message); outbox.committed(one)
        val two = requireNotNull(outbox.next(1)); assertEquals(EventMessage.Scroll(0, 20, true), two.message)
        assertFalse(two.requiresResponse); outbox.committed(two); outbox.restoreUnreliable(two)
        assertEquals(two.message, outbox.next(2)?.message)
        assertNull(EventPacket.decode(two.encoded().copyOf(12)))
    }
    @Test fun pointerAndActionRejectInvalidPayloads() {
        val packet = EventPacket(0, 0, EventMessage.Pointer(1f, 1f)).encoded()
        for (size in listOf(8, 12, 15, 17)) assertNull(EventPacket.decode(packet.copyOf(size)))
        val invalid = packet.clone(); java.nio.ByteBuffer.wrap(invalid).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(8, Float.NaN)
        assertNull(EventPacket.decode(invalid))
        val action = EventPacket(0, 0, EventMessage.Action(DesktopAction.ZOOM_IN)).encoded().apply { this[8] = 99 }
        assertNull(EventPacket.decode(action))
    }
}
