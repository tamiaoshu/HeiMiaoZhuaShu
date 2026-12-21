package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class HidReportTests {
    @Test fun compositeDescriptorHasMouseKeyboardConsumerAndMatchingBitLengths(){
        val bytes=HidReports.descriptor.map{it.toInt()and 255};var pos=0;var size=0;var count=0;var id=0;var page=0;var applications=0
        val inputs=mutableMapOf<Int,Int>();val outputs=mutableMapOf<Int,Int>();val pages=mutableSetOf<Int>();var pan=false
        while(pos<bytes.size){val prefix=bytes[pos++];val length=if(prefix and 3==3)4 else prefix and 3;var value=0;repeat(length){value=value or(bytes[pos++] shl(it*8))}
            when(prefix and 0xfc){0x04->{page=value;pages+=page};0x08->{if(page==12&&value==0x238)pan=true};0xa0->if(value==1)applications++;0x74->size=value;0x94->count=value;0x84->id=value;0x80->inputs[id]=(inputs[id]?:0)+size*count;0x90->outputs[id]=(outputs[id]?:0)+size*count}
        }
        assertEquals(3,applications);assertEquals(mapOf(1 to 56,2 to 64,3 to 16),inputs);assertEquals(mapOf(2 to 8),outputs);assertTrue(pan);assertTrue(pages.containsAll(listOf(1,7,9,12)))
    }
    @Test fun mouseBytesIncludeThreeButtonsSigned16AndBothWheels(){
        assertArrayEquals(byteArrayOf(7,1,-128,-1,127,-127,127),HidReports.mouse(7,-32767,32767,-127,127))
        assertEquals(1,HidReports.buttonBit(PointerButton.LEFT));assertEquals(2,HidReports.buttonBit(PointerButton.RIGHT))
        assertArrayEquals(ByteArray(7),HidReports.mouse(0))
    }
    @Test fun keyboardAndAllConsumerUsageVectors(){
        assertArrayEquals(byteArrayOf(2,0,0x28,0x52,0,0,0,0),HidReports.keyboard(setOf(0x52,0x28),2))
        assertArrayEquals(byteArrayOf(0xE9.toByte(),0),HidReports.consumer(RemoteKey.VOLUME_UP.consumer!!))
        assertArrayEquals(byteArrayOf(0xEA.toByte(),0),HidReports.consumer(RemoteKey.VOLUME_DOWN.consumer!!))
        assertArrayEquals(byteArrayOf(0xE2.toByte(),0),HidReports.consumer(RemoteKey.MUTE.consumer!!))
        assertArrayEquals(byteArrayOf(0xCD.toByte(),0),HidReports.consumer(RemoteKey.PLAY_PAUSE.consumer!!))
        assertArrayEquals(byteArrayOf(0xB6.toByte(),0),HidReports.consumer(RemoteKey.PREVIOUS.consumer!!))
        assertArrayEquals(byteArrayOf(0xB5.toByte(),0),HidReports.consumer(RemoteKey.NEXT.consumer!!))
        assertArrayEquals(byteArrayOf(0x24,2),HidReports.consumer(RemoteKey.BACK.consumer!!));assertArrayEquals(byteArrayOf(0x23,2),HidReports.consumer(RemoteKey.HOME.consumer!!))
    }
    @Test fun invalidReportsRejectedAndBootIdsFollowBluetoothStandard(){
        for(call in listOf({HidReports.mouse(8)},{HidReports.mouse(0,32768)},{HidReports.mouse(0,wheel=128)},{HidReports.keyboard((1..7).toSet())},{HidReports.consumer(1024)})){
            try{call();fail("应拒绝越界报告")}catch(_:IllegalArgumentException){}
        }
        val boot=HidReports.releases(true);assertEquals(listOf(2,1),boot.map{it.id});assertEquals(listOf(3,8),boot.map{it.bytes.size})
        assertEquals(listOf(1,2,3),HidReports.releases().map{it.id})
    }
    @Test fun pendingMotionIsNotConsumedWhenSendBusyAndChunksRemainBeforeUp(){
        val q=HidOutbox();assertTrue(q.button(PointerButton.LEFT,true));q.committed(q.peek()!!)
        q.move(70000.0,-1.0);assertTrue(q.button(PointerButton.LEFT,false));q.move(10.0,0.0)
        val first=q.peek()!!;assertArrayEquals(first.bytes,q.peek()!!.bytes)
        val reports=mutableListOf<ByteArray>();repeat(5){val r=q.peek()!!;reports+=r.bytes;q.committed(r)}
        assertEquals(listOf(1,1,1,0,0),reports.map{it[0].toInt()})
        fun dx(b:ByteArray)=((b[1].toInt()and 255)or(b[2].toInt()shl 8)).toShort().toInt()
        assertEquals(listOf(32767,32767,4466,0,10),reports.map(::dx))
    }
    @Test fun fractionalMotionAndScrollAreConservedAndSafetyDiscardsOldInputs(){
        val q=HidOutbox();repeat(4){q.move(.25,0.0,.25,-.25)}
        val r=q.peek()!!;assertArrayEquals(HidReports.mouse(0,1,0,1,-1),r.bytes);q.committed(r);assertNull(q.peek())
        q.button(PointerButton.LEFT,true);q.key(RemoteKey.UP,true);q.key(RemoteKey.VOLUME_UP,true);q.move(100.0,100.0)
        q.releaseAll();assertEquals(0,q.buttons)
        repeat(3){val release=q.peek()!!;assertTrue(release.bytes.all{it.toInt()==0});q.committed(release)}
        assertNull(q.peek())
    }
    @Test fun keyboardOwnershipAndConsumerReleaseDoNotReleaseAnotherHeldKey(){
        val q=HidOutbox();q.key(RemoteKey.LEFT,true);q.key(RemoteKey.RIGHT,true);q.key(RemoteKey.LEFT,false)
        assertArrayEquals(HidReports.keyboard(setOf(0x4f)),q.currentReport(HidReports.KEYBOARD))
        q.key(RemoteKey.VOLUME_UP,true);q.key(RemoteKey.MUTE,true);q.key(RemoteKey.VOLUME_UP,false)
        assertArrayEquals(HidReports.consumer(0xe2),q.currentReport(HidReports.CONSUMER))
        q.key(RemoteKey.MUTE,false);assertArrayEquals(HidReports.consumer(),q.currentReport(HidReports.CONSUMER))
    }
    @Test fun overflowFailsClosedAndBootDoesNotPretendToSupportMedia(){
        val q=HidOutbox(3);q.key(RemoteKey.UP,true);q.key(RemoteKey.UP,false);assertFalse(q.key(RemoteKey.UP,true))
        q.releaseAll();repeat(3){val r=q.peek()!!;assertTrue(r.bytes.all{it.toInt()==0});q.committed(r)}
        q.reset(true);assertFalse(q.key(RemoteKey.PLAY_PAUSE,true));q.move(300.0,0.0,1.0,1.0)
        assertEquals(2,q.peek()!!.id);assertArrayEquals(byteArrayOf(0,127,0),q.peek()!!.bytes)
    }
}

/** 同名用例来自WatchMouseCoreTests/WatchMouseCoreTests.swift和ReceiverTuningTests.swift；Mac文件不改。 */
class HidMiddleButtonTests {
    @Test fun middleAndLeftRemainIndependentAndSafetyReleasesBoth(){
        val q=HidOutbox();q.button(PointerButton.LEFT,true);q.committed(q.peek()!!)
        q.mouseButton(4,true);assertEquals(5,q.peek()!!.bytes[0].toInt());q.committed(q.peek()!!)
        q.mouseButton(4,false);assertEquals(1,q.peek()!!.bytes[0].toInt());q.committed(q.peek()!!)
        q.mouseButton(4,true);q.releaseAll();assertEquals(0,q.buttons);assertEquals(0,q.peek()!!.bytes[0].toInt())
    }
}
class HidSwiftPointerParityTests {
    private fun packet(time:Long,angle:Float=1f)=MotionPacket(0,time,angle,angle)
    @Test fun testFirstPacketOnlySetsClock(){assertEquals(PixelDelta(),HidPointerMapper().update(packet(0,5f)))}
    @Test fun testDirections(){val m=HidPointerMapper();m.update(packet(0,0f));val d=m.update(packet(20));assertTrue(d.dx>0);assertTrue(d.dy<0)}
    @Test fun testDeadzoneDropsTremor(){val m=HidPointerMapper();m.update(packet(0,0f));assertEquals(0.0,m.update(packet(20,.03f)).dx,0.0)}
    @Test fun testGapDropsPacketInsteadOfJumping(){val m=HidPointerMapper();m.update(packet(0,0f));assertEquals(PixelDelta(),m.update(packet(1000,30f)));assertNotEquals(PixelDelta(),m.update(packet(1020)))}
    @Test fun testFasterTurnMovesFartherPerDegree(){val slow=HidPointerMapper();val fast=HidPointerMapper();slow.update(packet(0));fast.update(packet(0));assertTrue(fast.update(packet(10)).dx>slow.update(packet(100)).dx)}
    @Test fun testClockWraparoundStaysContinuous(){val m=HidPointerMapper();m.update(packet(0xfffffff6L));assertTrue(m.update(packet(10)).dx>0)}
    @Test fun testChangesApplyOnNextPacketWithoutResettingClock(){val m=HidPointerMapper();var s=HidSettings(sensitivity=.5,deadzone=0.0,acceleration=false);s.configure(m);m.update(packet(0));assertEquals(PixelDelta(7.0,-7.0),m.update(packet(20)));s=s.copy(sensitivity=1.0,invertX=true,invertY=true);s.configure(m);assertEquals(PixelDelta(-14.0,14.0),m.update(packet(40)));s=s.copy(deadzone=60.0);s.configure(m);val zero=m.update(packet(60));assertEquals(0.0,zero.dx,0.0);assertEquals(0.0,zero.dy,0.0)}
    @Test fun testStandardAccelerationExactlyPreservesOriginalFormula(){val m=HidPointerMapper();m.update(packet(0));val expected=(50.0-2)*.02*(14+28*(50.0/120));assertEquals(expected,m.update(packet(20)).dx,1e-10)}
    @Test fun testAccelerationOffKeepsSameGainAtDifferentSpeeds(){val slow=HidPointerMapper();val fast=HidPointerMapper();for(m in listOf(slow,fast)){m.deadzone=0.0;m.accelerationEnabled=false;m.update(packet(0))};assertEquals(14.0,slow.update(packet(100)).dx,1e-10);assertEquals(14.0,fast.update(packet(10)).dx,1e-10)}
    @Test fun testStrengthScalesExistingBlendAndClampsAtFastSpeed(){val results=listOf(.5,1.0,1.5).map{strength->val m=HidPointerMapper();m.deadzone=0.0;m.accelerationStrength=strength;m.update(packet(0));m.update(packet(20,4f)).dx};assertEquals(listOf(112.0,168.0,224.0),results)}
    @Test fun testDragPrecisionOnlyScalesLeftHeldAndRestoresAfterRelease(){val s=HidSettings(sensitivity=.5);val d=PixelDelta(10.0,-6.0);assertEquals(PixelDelta(5.0,-3.0),s.drag(d,true));assertEquals(d,s.drag(d,false));assertEquals(d,s.copy(dragPrecision=false).drag(d,true));assertEquals(.5,s.sensitivity,0.0)}
    @Test fun touchpadUsesSensitivityInversionAndDragWithoutAngleGain(){val s=HidSettings(sensitivity=.5,invertX=true,invertY=true);assertEquals(PixelDelta(-5.0,2.0),s.pointer(10.0,-4.0,false));assertEquals(PixelDelta(-2.5,1.0),s.pointer(10.0,-4.0,true))}
    @Test fun settingsRoundTripAndInvalidChoicesMatchSwiftDefaults(){val s=HidSettings(.75,.5,false,1.5,false,true,true,.25,true);assertEquals(s,HidSettings.restored(s.storedValues()));assertEquals(HidSettings(),HidSettings.restored(mapOf("hidSensitivity" to -1,"hidDeadzone" to -2,"hidScrollSpeed" to 0,"hidStrength" to 99)));assertEquals(0.0,HidSettings.restored(mapOf("hidDeadzone" to 0)).deadzone,0.0)}
}
class HidSwiftScrollParityTests {
    @Test fun testSpeedAndInversionApplyToBothAxes(){val m=HidScrollMapper();assertEquals(Pair(-240,180),m.update(-120,90,2.0,false));assertEquals(Pair(240,-180),m.update(-120,90,2.0,true))}
    @Test fun testFractionalScrollIsConservedIndependentlyForBothAxes(){val m=HidScrollMapper();var v=0;var h=0;repeat(100){val d=m.update(1,-3,.25,false);v+=d.first;h+=d.second};assertEquals(25,v);assertEquals(-75,h)}
    @Test fun testResetPreventsOldRemainderLeakingToNewDirectionOrSession(){val m=HidScrollMapper();m.update(1,1,.75,false);m.reset();assertEquals(Pair(0,0),m.update(1,1,.25,true))}
    @Test fun testExtremeValuesSaturateAndDoNotPoisonNextScroll(){val m=HidScrollMapper();assertEquals(Pair(Int.MAX_VALUE,Int.MIN_VALUE),m.update(Int.MIN_VALUE,Int.MAX_VALUE,3.0,true));assertEquals(Pair(1,-1),m.update(1,-1,1.0,false))}
    @Test fun testInvalidSpeedProducesNoEvents(){val m=HidScrollMapper();for(speed in listOf(0.0,-1.0,Double.POSITIVE_INFINITY,Double.NaN))assertEquals(Pair(0,0),m.update(1,1,speed,false))}
}
class HidRecoveryAndGestureTests {
    @Test fun threeConsecutiveFailuresStopAndOnlyExplicitRetryRestarts(){val b=HidRecoveryBudget();repeat(3){assertTrue(b.begin());assertFalse(b.blocked);b.failed("注册失败${it+1}")};assertTrue(b.blocked);assertFalse(b.begin());assertEquals("注册失败3",b.reason);b.retry();assertTrue(b.begin());assertEquals(1,b.attempts)}
    @Test fun fullSuccessResetsFailuresForLaterUnexpectedUnregistration(){val b=HidRecoveryBudget();b.begin();b.failed("断开");b.begin();b.succeeded();assertEquals(0,b.attempts);assertFalse(b.blocked);assertTrue(b.begin());assertEquals(1,b.attempts)}
    @Test fun invalidStoredMethodDefaultsToDedicated(){assertEquals(ConnectionMethod.DEDICATED,ConnectionMethod.restored("bad"));assertEquals(ConnectionMethod.HID,ConnectionMethod.restored("HID"))}
    @Test fun universalSuppressesThreeFingerPinchAndNavigationButKeepsTwoFingerScroll(){
        fun p(id:Long,x:Float,y:Float)=TouchContact(id,x,y)
        val g=TouchGestures(8f,inputMode=InputMode.TOUCHPAD,desktopGestures=false)
        g.frame(0,listOf(p(1,0f,0f),p(2,100f,0f),p(3,200f,0f)));assertTrue(g.frame(50,listOf(p(1,0f,-100f),p(2,100f,-100f),p(3,200f,-100f))).isEmpty())
        g.cancel();g.frame(100,listOf(p(1,0f,0f),p(2,100f,0f)));assertTrue(g.frame(150,listOf(p(1,-50f,0f),p(2,150f,0f))).isEmpty())
        g.cancel();g.frame(200,listOf(p(1,0f,0f),p(2,100f,0f)));val out=g.frame(250,listOf(p(1,100f,0f),p(2,200f,0f)));assertTrue(out.isNotEmpty());assertTrue(out.all{it is GestureAction.Scroll})
    }
}
