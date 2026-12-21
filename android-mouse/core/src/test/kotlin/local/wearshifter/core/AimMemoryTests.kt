package local.wearshifter.core

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class AimMemoryTests {
    private val laptop=AimDisplay(0x8001,true)
    private val monitor=AimDisplay(0x8002,false)
    private val pair=AimLayout("A",listOf(laptop,monitor))
    private val desktop=AimProfile("A",monitor.id)
    private fun pose(degrees:Double):AimPose {
        val a=Math.toRadians(degrees)/2
        return AimPose.of(0.0,0.0,-sin(a),cos(a))!!
    }

    @Test fun rememberedLayoutSurvivesReorderUnplugAndReplugWithoutCrossingHosts() {
        val values=mutableMapOf<String,Any>(pair.key to monitor.id, "aim.v1.A.32770.comfort" to AimMap.comfort.encode())
        val single=AimLayout("A",listOf(laptop))
        assertEquals(laptop,single.choose(values))
        values[single.key]=laptop.id
        values[pair.preferredKey]=laptop.id
        assertEquals(monitor,pair.choose(values,single.displays))
        assertEquals(monitor,AimLayout("A",pair.displays.reversed()).choose(values))
        assertEquals(laptop,AimLayout("B",pair.displays).choose(values))
        assertFalse(AimProfile("B",monitor.id).known(values))
        assertNull(AimLayout("A",emptyList()).choose(values))
        values.remove(pair.key)
        assertEquals(monitor,pair.choose(values,single.displays))
        assertEquals(laptop,pair.choose(values))
    }
    @Test fun legacyNaturalFlagAndAngleStringNeverCollideAndStabilityBelongsToDisplay() {
        val values=mutableMapOf<String,Any>("aim.v1.A.32770.natural" to true,"aim.v1.A.32770.scale" to .7f)
        assertTrue(desktop.natural(values))
        assertNull(desktop.map(values,true))
        values[desktop.rangeKey(true)]=AimMap.comfort.encode()
        assertTrue(desktop.known(values))
        values[desktop.modeKey]=false
        assertFalse(desktop.natural(values))
        assertNotNull(desktop.map(values,true))
        assertFalse(desktop.known(values))
        values["${desktop.key}.stability"]="STRONG"
        assertEquals(AimStability.STRONG,desktop.stability(values))
        assertEquals(AimStability.NORMAL,AimProfile("A",laptop.id).stability(values))
        assertEquals(.7f,desktop.scale(values))
        values["${desktop.key}.scale"]=Float.NaN
        assertEquals(1f,desktop.scale(values))
    }
    @Test fun uniformIsDefaultWithoutErasingCalibratedProfilesOrChangingOtherDisplays() {
        val values=mutableMapOf<String,Any>(desktop.modeKey to true,desktop.rangeKey(true) to AimMap.comfort.encode())
        assertEquals(AimMapping.UNIFORM,desktop.mapping(values))
        values[desktop.uniformKey]=false
        assertEquals(AimMapping.NATURAL,desktop.mapping(values))
        values[desktop.modeKey]=false
        assertEquals(AimMapping.COMFORT,desktop.mapping(values))
        assertEquals(AimMapping.UNIFORM,AimProfile("A",laptop.id).mapping(values))
        assertEquals(AimMap.comfort.corners,desktop.map(values,true)!!.corners)
    }
    @Test fun autoResumeRecognizesOldRangesAndQuickCenterButNeverOverridesPause() {
        val v=mutableMapOf<String,Any>(desktop.rangeKey(false) to AimMap.comfort.encode())
        assertTrue(pair.canResume(v,monitor))
        assertFalse(pair.canResume(v,laptop))
        v["aim.paused.A"]=true
        assertFalse(pair.canResume(v,monitor))
        v.clear()
        v[pair.preferredKey]=monitor.id
        assertTrue(pair.canResume(v,monitor))
        assertFalse(pair.canResume(v,null))
        v.clear()
        v["${desktop.rangeKey(false)}.used"]=true
        assertTrue(pair.canResume(v,monitor))
    }
    @Test fun reconnectInitializesFreshOriginAndReuseDoesNotMoveTheCenter() {
        val start=AimStart()
        var time=1_000_000_000L
        repeat(25) {
            time+=10_000_000L
            assertNull(start.sample(time,pose(it*2.0)))
        }
        var center:AimOrigin?=null
        repeat(20) {
            time+=10_000_000L
            center=start.sample(time,pose(179.0+.03*sin(it.toDouble())))
        }
        val tracker=AimTracker(center!!,AimMap.comfort)
        val p=tracker.update(time,pose(-175.0))
        assertEquals(.75,p.x,.001)
        assertSame(tracker,tracker.adjusted(1.0,AimStability.NORMAL))
        val stable=tracker.adjusted(1.0,AimStability.STRONG)
        assertEquals(p,stable.update(time+5_000_000,pose(-175.0)))
        assertTrue(stable.reanchor(pose(-155.0)))
        assertEquals(p.x,stable.adjusted(.7,AimStability.NORMAL).update(time+10_000_000,pose(-155.0)).x,.0001)
    }
    @Test fun displaySubscriptionUsesReliableStreamAndRoundTripsWithMac() {
        val message=EventMessage.Aim(AimFrame(0,AimStep.DISPLAYS,watchDisplays=true))
        val packet=EventPacket(5,10,message)
        assertEquals(packet,EventPacket.decode(packet.encoded()))
        assertTrue(packet.requiresResponse)
        assertArrayEquals(byteArrayOf(8,1,0,0,0,0,0,0),packet.encoded().copyOfRange(8,16))
        assertFalse(WifiPackets.allows(ClassicFrame(2,packet.encoded())))
    }
}
