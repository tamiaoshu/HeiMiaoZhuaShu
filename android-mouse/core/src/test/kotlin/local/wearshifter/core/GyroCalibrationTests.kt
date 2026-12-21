package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class GyroCalibrationTests {
    private val calibration = GyroCalibration()
    private val offset = Vector3(.005, -.003, .002)
    private var now = 1_000_000_000L
    private fun sample(rate: Vector3, times: Int = 1) {
        repeat(times) { now += 5_000_000; calibration.observe(now, rate) }
    }

    @Test fun movingThenStillCorrectsBiasWithoutEatingTheNextMotion() {
        sample(Vector3(0.7, 0.2, -0.5), 100)
        sample(offset, 75)
        assertTrue(calibration.finish(now))
        assertEquals(Vector3.ZERO, calibration.correct(offset))
        val movement = Vector3(.7, -.5, .3)
        assertTrue((calibration.correct(offset + movement) - movement).length < 1e-9)
    }

    @Test fun shortShakyOrInterruptedHoldCannotTeachANewBias() {
        sample(offset, 75)
        assertTrue(calibration.finish(now))
        sample(Vector3.ZERO, 28)
        assertFalse(calibration.finish(now))
        repeat(80) { sample(Vector3(if (it % 2 == 0) .009 else -.009, 0.0, 0.0)) }
        assertFalse(calibration.finish(now))
        sample(Vector3.ZERO, 80)
        sample(Vector3(.1, .2, .1))
        assertFalse(calibration.finish(now))
        sample(Vector3.ZERO, 80)
        assertFalse(calibration.finish(now + 150_000_000))
        sample(Vector3.ZERO, 80)
        calibration.resetWindow()
        assertFalse(calibration.finish(now))
        assertEquals(Vector3.ZERO, calibration.correct(offset))
    }

    @Test fun recouplingSkipsOldSamplesAndStartsAtRestWithoutLosingSequence() {
        val stream = PhoneMotionStream().apply { singleSample = true }
        val gravity = Vector3(0.0, -1.0, 0.0)
        val rate = Vector3(0.0, 1.0, 0.0)
        stream.add(1.0, rate, gravity)
        val first = stream.takePacketIfReady(true)!!
        stream.add(1.01, rate, gravity)
        stream.reset()
        assertNull(stream.takePacketIfReady(true))
        stream.add(2.05, rate, gravity)
        val fresh = stream.takePacketIfReady(true)!!
        assertEquals(first.sequence + 1, fresh.sequence)
        assertEquals(0f, fresh.yawDegrees, 0f)
        stream.add(2.06, rate, gravity)
        assertTrue(stream.takePacketIfReady(true)!!.yawDegrees != 0f)
    }
}
