package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** 与 phone-mouse/Tests/PhoneMouseCoreTests/PhoneMotionTests.swift 的 15 个方法同名对应。 */
class PhoneRateMapperTests {
    private val degrees = 180 / Math.PI
    private fun assertDirections(gravity: Vector3, turnRight: Vector3, raise: Vector3) {
        val mapper = PhoneRateMapper()
        val yaw = requireNotNull(mapper.rates(turnRight, gravity))
        assertEquals(degrees, yaw.yaw, 1e-9); assertEquals(0.0, yaw.pitch, 1e-9)
        val pitch = requireNotNull(mapper.rates(raise, gravity))
        assertEquals(0.0, pitch.yaw, 1e-9); assertEquals(degrees, pitch.pitch, 1e-9)
        val reverse = requireNotNull(mapper.rates(-turnRight - raise, gravity))
        assertEquals(-degrees, reverse.yaw, 1e-9); assertEquals(-degrees, reverse.pitch, 1e-9)
    }
    @Test fun testPortraitScreenFacingUser() = assertDirections(v(0,-1,0),v(0,-1,0),v(1,0,0))
    @Test fun testLandscapeBothDirections() {
        assertDirections(v(-1,0,0),v(-1,0,0),v(0,-1,0))
        assertDirections(v(1,0,0),v(1,0,0),v(0,1,0))
    }
    @Test fun testFlatScreenUpTopTowardMac() = assertDirections(v(0,0,-1),v(0,0,-1),v(1,0,0))
    @Test fun testRollDoesNotMoveCursor() {
        listOf(v(0,-1,0) to v(0,0,-1),v(-1,0,0) to v(0,0,-1),v(0,0,-1) to v(0,1,0)).forEach { (gravity,roll) ->
            val rate=requireNotNull(PhoneRateMapper().rates(roll,gravity))
            assertEquals(0.0,rate.yaw,1e-9); assertEquals(0.0,rate.pitch,1e-9)
        }
    }
    @Test fun testTiltedHoldsStillGiveRightAndUp() {
        for (index in 0..6) {
            val tilt=index*Math.PI/12
            val up=Vector3(0.0,cos(tilt),sin(tilt))
            assertDirections(-up,-up,v(1,0,0))
        }
    }
    @Test fun testInvalidSensorDataIsRejected() {
        val mapper=PhoneRateMapper()
        assertNull(mapper.rates(Vector3.ZERO,Vector3.ZERO))
        assertNull(mapper.rates(Vector3(Double.NaN,0.0,0.0),v(0,-1,0)))
    }
    @Test fun testSmallMotionIsNotFilteredOnPhone() {
        val rates=requireNotNull(PhoneRateMapper().rates(Vector3(0.0,-0.0001,0.0),v(0,-1,0)))
        assertEquals(0.0001*degrees,rates.yaw,1e-12)
    }
}

class PhoneMotionStreamTests {
    private val degrees=180/Math.PI
    private fun add(stream: PhoneMotionStream,time:Double,rotation:Vector3=v(0,-1,0)) = stream.add(time,rotation,v(0,-1,0))
    @Test fun fastStreamDeliversEverySampleAndCoalescesOnlyWhenBusy() {
        val stream = PhoneMotionStream().apply { singleSample = true }
        add(stream, 10.0)
        assertNotNull(stream.takePacketIfReady(true))
        add(stream, 10.005)
        assertEquals(degrees * 0.005, stream.takePacketIfReady(true)!!.yawDegrees.toDouble(), 1e-6)
        add(stream, 10.010)
        assertFalse(stream.sendIfReady(true) { false })
        add(stream, 10.015)
        assertEquals(degrees * 0.010, stream.takePacketIfReady(true)!!.yawDegrees.toDouble(), 1e-6)
        assertNull(stream.takePacketIfReady(true))
    }
    @Test fun testTwoSamplesProduceV1PacketWithIntegratedAngle() {
        val stream=PhoneMotionStream()
        val rotation=Vector3(0.5,-1.0,0.0)
        add(stream,10.0,rotation); assertNull(stream.takePacketIfReady(true))
        add(stream,10.01,rotation)
        val packet=requireNotNull(stream.takePacketIfReady(true))
        assertEquals(degrees*0.01,packet.yawDegrees.toDouble(),1e-6)
        assertEquals(degrees*0.005,packet.pitchDegrees.toDouble(),1e-6)
        assertEquals(10_010L,packet.timeMillis); assertEquals(0,packet.sequence)
        assertEquals(15,packet.encoded().size); assertEquals(1,packet.encoded().first().toInt())
        assertEquals(packet,MotionPacket.decode(packet.encoded()))
        assertNull(stream.takePacketIfReady(true))
    }
    @Test fun testCongestionAccumulatesAndReadyCallbackFlushesWithoutNewSample() {
        val stream=PhoneMotionStream(); add(stream,20.0)
        for(index in 1..8) { add(stream,20+index*0.01); assertNull(stream.takePacketIfReady(false)) }
        val accumulated=requireNotNull(stream.takePacketIfReady(true))
        assertEquals(degrees*0.08,accumulated.yawDegrees.toDouble(),1e-6)
        assertEquals(0,accumulated.sequence)
        add(stream,20.09); assertNull(stream.takePacketIfReady(true)); add(stream,20.10)
        val next=requireNotNull(stream.takePacketIfReady(true))
        assertEquals(degrees*0.02,next.yawDegrees.toDouble(),1e-6); assertEquals(1,next.sequence)
    }
    @Test fun testVariableSampleIntervalsUseActualTime() {
        val stream=PhoneMotionStream(); add(stream,1.0); add(stream,1.007); add(stream,1.023)
        assertEquals(degrees*0.023,requireNotNull(stream.takePacketIfReady(true)).yawDegrees.toDouble(),1e-6)
    }
    @Test fun testResetDiscardsUnsentMotionButKeepsSequenceContinuous() {
        val stream=PhoneMotionStream(); add(stream,1.0); add(stream,1.01)
        val before=requireNotNull(stream.takePacketIfReady(true))
        add(stream,1.02); add(stream,1.03); assertNull(stream.takePacketIfReady(false))
        stream.reset(); assertNull(stream.takePacketIfReady(true))
        add(stream,100.0,Vector3.ZERO); add(stream,100.01,Vector3.ZERO)
        val after=requireNotNull(stream.takePacketIfReady(true))
        assertEquals(0f,after.yawDegrees); assertEquals(0f,after.pitchDegrees)
        assertEquals((before.sequence+1) and 0xffff,after.sequence)
    }
    @Test fun testLongSensorGapDoesNotInventMotion() {
        val stream=PhoneMotionStream(); add(stream,1.0); add(stream,1.01); add(stream,2.0)
        assertEquals(degrees*0.01,requireNotNull(stream.takePacketIfReady(true)).yawDegrees.toDouble(),1e-6)
    }
    @Test fun testOutOfOrderAndInvalidTimestampsDoNotIntegrate() {
        val stream=PhoneMotionStream(); add(stream,1.0); add(stream,Double.NaN); add(stream,0.9); add(stream,1.0)
        assertNull(stream.takePacketIfReady(true)); add(stream,1.01)
        assertEquals(degrees*0.01,requireNotNull(stream.takePacketIfReady(true)).yawDegrees.toDouble(),1e-6)
    }
    @Test fun testSimulated100HzStreamProduces50PacketsPerSecond() {
        val stream=PhoneMotionStream(); val packets=mutableListOf<MotionPacket>()
        for(index in 0 until 200) { add(stream,index/100.0,Vector3.ZERO); stream.takePacketIfReady(true)?.let { packets+=it } }
        assertEquals(100,packets.size); assertEquals((0 until 100).toList(),packets.map { it.sequence })
    }
    @Test fun testTimestampAndSequenceWrapRemainV1Compatible() {
        val stream=PhoneMotionStream(); val base=0xffff_ffffL/1_000.0
        add(stream,base); add(stream,base+0.02)
        assertTrue(requireNotNull(stream.takePacketIfReady(true)).timeMillis<25)
        for(index in 1..65_536) {
            val time=base+index*0.02; add(stream,time+0.01); add(stream,time+0.02)
            assertEquals(index and 0xffff,requireNotNull(stream.takePacketIfReady(true)).sequence)
        }
    }
}

internal fun v(x:Int,y:Int,z:Int)=Vector3(x.toDouble(),y.toDouble(),z.toDouble())
