package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class TouchGestureTests {
    private fun p(id: Long = 1, x: Float = 0f, y: Float = 0f, down: Boolean = true) = TouchContact(id, x, y, down)
    private val leftDown = GestureAction.Button(PointerButton.LEFT, ButtonPhase.DOWN)
    private val leftUp = GestureAction.Button(PointerButton.LEFT, ButtonPhase.UP)
    private val leftClick = listOf(leftDown, leftUp)
    private val rightClick = listOf(GestureAction.Button(PointerButton.RIGHT, ButtonPhase.DOWN), GestureAction.Button(PointerButton.RIGHT, ButtonPhase.UP))
    @Test fun singleTapEmitsDownAndUpImmediately() {
        val g = TouchGestures(8f)
        assertTrue(g.frame(0, listOf(p())).isEmpty())
        assertEquals(leftClick, g.frame(60, listOf(p(down = false))))
        assertTrue(g.advance(300).isEmpty())
    }
    @Test fun doubleTapIsTwoImmediateClicksWithoutWaitingForAnotherTap() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p())); assertEquals(leftClick, g.frame(40, listOf(p(down = false))))
        g.frame(100, listOf(p())); assertEquals(leftClick, g.frame(140, listOf(p(down = false))))
    }
    @Test fun twoFingerTapWaitsForBothFingersAndOnlyClicksRight() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p())); g.frame(20, listOf(p(), p(2)))
        assertTrue(g.frame(60, listOf(p(down = false), p(2))).isEmpty())
        assertEquals(rightClick, g.frame(80, listOf(p(2, down = false))))
    }
    @Test fun simultaneousTwoFingerTapIsRightClick() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p(), p(2)))
        assertEquals(rightClick, g.frame(50, listOf(p(down = false), p(2, down = false))))
    }
    @Test fun longPressStartsDragOnceAndLiftReleasesWithoutScrollOrClick() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p()))
        assertTrue(g.advance(299).isEmpty()); assertEquals(listOf(leftDown), g.advance(300))
        assertTrue(g.advance(600).isEmpty())
        assertTrue(g.frame(650, listOf(p(x = 100f, y = 200f))).isEmpty())
        assertEquals(listOf(leftUp), g.frame(700, listOf(p(x = 100f, y = 200f, down = false))))
    }
    @Test fun swipeNeverClicksAndKeepsAxisLocked() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p()))
        assertEquals(listOf(GestureAction.Scroll(12f, 0f)), g.frame(50, listOf(p(x = 20f, y = 10f))))
        assertEquals(listOf(GestureAction.Scroll(1f, 0f)), g.frame(350, listOf(p(x = 21f, y = 100f))))
        assertTrue(g.frame(400, listOf(p(x = 21f, y = 100f, down = false))).isEmpty())
    }
    @Test fun movementBeforeLongPressDeadlineChoosesScrollAndCancelsTimer() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p()))
        assertEquals(listOf(GestureAction.Scroll(0f, -12f)), g.frame(299, listOf(p(y = -20f))))
        assertNull(g.deadlineMillis); assertTrue(g.advance(300).isEmpty())
    }
    @Test fun twoFingerMovementNeverClicksOrScrollsEvenAfterFirstFingerLifts() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p(), p(2)))
        assertTrue(g.frame(50, listOf(p(), p(2, x = 20f))).isEmpty())
        assertTrue(g.frame(100, listOf(p(), p(2, x = 20f, down = false))).isEmpty())
        assertTrue(g.advance(400).isEmpty())
        assertTrue(g.frame(450, listOf(p(y = 100f, down = false))).isEmpty())
    }
    @Test fun cancellingDragReleasesOnceAndCannotEmitDelayedPress() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p())); assertEquals(listOf(leftDown), g.advance(300))
        assertEquals(listOf(leftUp), g.cancel()); assertTrue(g.cancel().isEmpty())
        assertTrue(g.advance(1000).isEmpty())
    }
    @Test fun cancellingPendingTapNeverClicksAndRecognizerCanBeReused() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p())); assertTrue(g.cancel().isEmpty()); assertTrue(g.advance(500).isEmpty())
        g.frame(1000, listOf(p())); assertEquals(leftClick, g.frame(1050, listOf(p(down = false))))
    }
    @Test fun timingAndSystemSlopAreConfigurable() {
        val g = TouchGestures(20f, 500)
        g.frame(0, listOf(p())); assertTrue(g.frame(200, listOf(p(x = 19f))).isEmpty())
        assertTrue(g.advance(499).isEmpty()); assertEquals(listOf(leftDown), g.advance(500))
        assertEquals(listOf(leftUp), g.cancel())
    }
    @Test fun twoFingerLongHoldAndThirdFingerAreIgnored() {
        for (contacts in listOf(listOf(p(), p(2)), listOf(p(), p(2), p(3)))) {
            val g = TouchGestures(8f)
            g.frame(0, contacts); assertTrue(g.advance(300).isEmpty())
            assertTrue(g.frame(400, contacts.map { it.copy(pressed = false) }).isEmpty())
        }
    }
    @Test fun secondFingerDuringDragSafelyReleasesAndSuppressesRightClick() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p())); g.advance(300)
        assertEquals(listOf(leftUp), g.frame(350, listOf(p(), p(2))))
        assertTrue(g.frame(400, listOf(p(down = false), p(2, down = false))).isEmpty())
    }
    @Test fun disappearingPointerReleasesDragInsteadOfClicking() {
        val g = TouchGestures(8f)
        g.frame(0, listOf(p())); g.advance(300)
        assertEquals(listOf(leftUp), g.frame(400, emptyList()))
    }
}
