package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class AndroidAdapterTests {
    private val g=AndroidSensorAdapter.STANDARD_GRAVITY
    private fun check(rawGravity:Vector3,yaw:Vector3,pitch:Vector3,expectedGravity:Vector3) {
        val iosGravity=AndroidSensorAdapter.gravityToIOS(rawGravity)
        assertEquals(expectedGravity.x,iosGravity.x,1e-12)
        assertEquals(expectedGravity.y,iosGravity.y,1e-12)
        assertEquals(expectedGravity.z,iosGravity.z,1e-12)
        val mapper=PhoneRateMapper()
        assertEquals(180/Math.PI,requireNotNull(mapper.rates(AndroidSensorAdapter.gyroToIOS(yaw),iosGravity)).yaw,1e-9)
        assertEquals(180/Math.PI,requireNotNull(mapper.rates(AndroidSensorAdapter.gyroToIOS(pitch),iosGravity)).pitch,1e-9)
    }
    @Test fun portraitGravitySignUnitsAndDirections() = check(Vector3(0.0,g,0.0),v(0,-1,0),v(1,0,0),v(0,-1,0))
    @Test fun landscapeGravitySignUnitsAndDirections() {
        check(Vector3(g,0.0,0.0),v(-1,0,0),v(0,-1,0),v(-1,0,0))
        check(Vector3(-g,0.0,0.0),v(1,0,0),v(0,1,0),v(1,0,0))
    }
    @Test fun flatScreenUpGravitySignUnitsAndDirections() = check(Vector3(0.0,0.0,g),v(0,0,-1),v(1,0,0),v(0,0,-1))
    @Test fun sensorTimestampUsesNanoseconds() = assertEquals(1.23456789,AndroidSensorAdapter.seconds(1_234_567_890L),1e-12)
    @Test fun rejectedWriteKeepsMotionAndSequence() {
        val stream=PhoneMotionStream()
        stream.add(1.0,v(0,-1,0),v(0,-1,0)); stream.add(1.01,v(0,-1,0),v(0,-1,0))
        assertFalse(stream.sendIfReady(true) { false })
        stream.add(1.02,v(0,-1,0),v(0,-1,0))
        val packet=requireNotNull(stream.takePacketIfReady(true))
        assertEquals(0,packet.sequence); assertEquals(0.02*180/Math.PI,packet.yawDegrees.toDouble(),1e-6)
    }
    @Test fun asynchronousFailedWriteReturnsMotionToAccumulator() {
        val stream=PhoneMotionStream()
        stream.add(1.0,v(0,-1,0),v(0,-1,0)); stream.add(1.01,v(0,-1,0),v(0,-1,0))
        val failed=requireNotNull(stream.takePacketIfReady(true))
        stream.add(1.02,v(0,-1,0),v(0,-1,0)); stream.restoreMotion(failed)
        assertEquals(0.02*180/Math.PI,requireNotNull(stream.takePacketIfReady(true)).yawDegrees.toDouble(),1e-6)
    }
    @Test fun wireBytesMatchSwiftLittleEndianLayout() {
        val packet=MotionPacket(0x1234,0x12345678,-1.25f,0.5f)
        val expected=byteArrayOf(1,0x34,0x12,0x78,0x56,0x34,0x12,0,0,0xa0.toByte(),0xbf.toByte(),0,0,0,0x3f)
        assertArrayEquals(expected,packet.encoded()); assertEquals(packet,MotionPacket.decode(expected))
        assertNull(MotionPacket.decode(byteArrayOf(1,2,3)))
        assertNull(MotionPacket.decode(expected.clone().apply { this[0]=99 }))
    }
    @Test fun watchAccumulatorAndLossCounterPreserveWrapBehavior() {
        val accumulator=MotionAccumulator(); accumulator.add(1.0,-1.0); accumulator.add(2.0,-1.0)
        val first=accumulator.drain(10); val second=accumulator.drain(20)
        assertEquals(3f,first.yawDegrees); assertEquals(-2f,first.pitchDegrees)
        assertEquals(0f,second.yawDegrees); assertEquals(1,second.sequence)
        val loss=LossCounter(); listOf(65_534,65_535,0,3).forEach(loss::record)
        assertEquals(4,loss.received); assertEquals(2,loss.lost)
    }
}
