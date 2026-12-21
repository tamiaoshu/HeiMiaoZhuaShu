package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class ScreenAimTests {
    private fun turn(yaw: Double, down: Double = 0.0, tilt: Double = 0.0): AimPose {
        val z = -Math.toRadians(yaw)/2
        val x = Math.toRadians(tilt-down)/2
        return AimPose.of(sin(x)*cos(z), sin(x)*sin(z), cos(x)*sin(z), cos(x)*cos(z))!!
    }
    private fun checkPoint(actual: AimPoint, x: Double, y: Double, eps: Double = 1e-6) {
        assertEquals(x, actual.x, eps)
        assertEquals(y, actual.y, eps)
    }
    @Test fun holdsAndWrappedHeadingsUseOneStableReference() {
        for (tilt in listOf(0.0, 42.0, 89.0)) {
            val center = AimOrigin.from(turn(178.0, tilt = tilt))!!
            checkPoint(center.angles(turn(190.0, -7.0, tilt)),12.0,-7.0)
            checkPoint(center.angles(turn(166.0, 7.0, tilt)),-12.0,7.0)
        }
        assertNull(AimPose.of(Double.NaN, 0.0, 0.0, 1.0))
    }
    @Test fun asymmetricCornersAndCenterLandExactlyAndEdgesClamp() {
        val samples=listOf(AimPoint(-14.0,-8.0),AimPoint(11.0,-6.0),AimPoint(13.0,8.0),AimPoint(-10.0,6.0))
        val map = AimMap.create(samples)!!
        samples.forEachIndexed { i, point ->
            assertEquals(AimMap.targets[i], map.project(point))
            checkPoint(map.project(point*.5), if(i==0||i==3) .25 else .75, if(i<2) .25 else .75)
        }
        checkPoint(map.project(AimPoint.ZERO),.5,.5)
        checkPoint(AimMap.comfort.project(AimPoint(29.0,-9.0)),1.0,0.0)
        assertNull(AimMap.create(samples.reversed()))
        assertNull(AimMap.create(samples.map { it*.02 }))
        assertNull(AimMap.decode("invalid"))
        assertEquals(samples,AimMap.decode(map.encode())!!.corners)
    }
    @Test fun pointWithoutMovementOrWrongQuadrantDoesNotAdvanceAndCenterIsVerified() {
        val wizard = AimCapture(full=true)
        var time=1_000_000_000L
        fun hold(yaw: Double, pitch: Double, n: Int=145) {
            repeat(n){time+=10_000_000; wizard.observe(time,turn(yaw,pitch))}
        }
        hold(0.0,0.0)
        assertEquals(1,wizard.step)
        hold(0.0,0.0);hold(10.0,6.0)
        assertEquals(1,wizard.step)
        hold(-12.0,-7.0,24)
        hold(-16.0,-8.0,25)
        assertEquals(1,wizard.step)
        hold(-12.0,-7.0);hold(12.0,-7.0);hold(12.0,7.0);hold(-12.0,7.0)
        assertEquals(5,wizard.step)
        hold(5.0,0.0)
        assertNull(wizard.result)
        hold(0.0,0.0)
        assertNotNull(wizard.result)
        checkPoint(wizard.result!!.map!!.project(AimPoint(6.0,3.5)),.75,.75)
    }
    @Test fun livePreviewShowsMotionBeforeHoldAndDoesNotRecordHalfwayPauses() {
        val wizard=AimCapture(true)
        var time=1_000_000_000L
        fun hold(x:Double,y:Double,n:Int=115) {
            repeat(n) { time+=10_000_000; wizard.observe(time,turn(x,y)) }
        }
        assertNull(wizard.preview)
        hold(0.0,0.0)
        checkPoint(wizard.preview!!,.5,.5)
        hold(-6.0,-3.5,8)
        checkPoint(wizard.preview!!,.25,.25,.004)
        hold(-6.0,-3.5)
        assertEquals(1,wizard.step)
        assertEquals(0,wizard.progress)
        hold(12.0,7.0)
        checkPoint(wizard.preview!!,1.0,1.0,.001)
        assertEquals(1,wizard.step)
        hold(-12.0,-7.0)
        assertEquals(2,wizard.step)
        wizard.back()
        wizard.useCurrentCorner()
        hold(-6.0,-3.5)
        assertEquals(2,wizard.step)
        assertFalse(wizard.manual)
        wizard.back();wizard.back()
        assertNull(wizard.preview)
    }
    @Test fun quickCenterToFiveUsesExistingOriginAndScaleUntilClutched() {
        val tracker=AimTracker(AimOrigin.from(turn(173.0))!!,AimMap.comfort,.75)
        val capture=AimCapture(true,tracker.map,tracker.scale,tracker.calibratedCenter)
        assertEquals(1,capture.step)
        capture.observe(1_000_000,turn(168.5))
        checkPoint(capture.preview!!,.25,.5)
        tracker.update(2_000_000,turn(175.0))
        tracker.reanchor(turn(173.0))
        assertNull(tracker.calibratedCenter)
        assertEquals(0,AimCapture(true,initialCenter=tracker.calibratedCenter).step)
    }
    @Test fun sameHeadingAfterSlowAndFastMovesAndClutchKeepsItsPosition() {
        for (n in listOf(20,120)) {
            val start=AimOrigin.from(turn(0.0))!!
            val tracker=AimTracker(start,AimMap.comfort)
            var t=0L
            fun sample(yaw:Double): AimPoint {t+=5_000_000;return tracker.update(t,turn(yaw))}
            repeat(n){sample(12.0*(it+1)/n)}
            repeat(50){sample(12.0)}
            checkPoint(sample(12.0),1.0,.5,.002)
            repeat(60){sample(6.0)}
            checkPoint(sample(6.0),.75,.5,.002)
            tracker.reanchor(turn(-8.0))
            checkPoint(sample(-8.0),.75,.5,.002)
            repeat(60){sample(-14.0)}
            checkPoint(sample(-14.0),.5,.5,.002)
        }
    }

    @Test fun handTremorStopsEvenAtSmallRangeWithoutBlockingNudgesOrFastTurns() {
        for(scale in listOf(.65,1.0)) {
            val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort,scale)
            var t=1_000_000_000L
            fun aim(x:Double,y:Double=0.0):AimPoint { t+=5_000_000; return tracker.update(t,turn(x,y)) }
            repeat(80){aim(3.0)}
            val rest=tracker.point
            repeat(400){
                val r=it*PI/100
                val p=aim(3+.08*(.78*sin(9*r)+.22*sin(3*r)),.08*(.85*cos(10*r)+.15*sin(3.5*r)))
                assertTrue((p-rest).length<.0005)
            }
            repeat(80){aim(3.0)}
            for(i in 1..12) aim(3.0+i*.005)
            assertTrue(tracker.point.x>rest.x+.0005)
            repeat(6){aim(-2.0)}
            assertEquals(.5-2/(24*scale),tracker.point.x,.015/scale)
        }
    }

    @Test fun relativeDeadzoneHoldsAgainstSlowDriftAndNeverReplaysItOnRelease() {
        for (mode in AimStability.entries) {
            val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort,.65,mode)
            var t=1_000_000_000L
            fun feed(x:Double,y:Double,v:Double):AimPoint {
                t+=5_000_000L
                tracker.rate(t,Rates(v,-v),2.0)
                return tracker.update(t,turn(x,y))
            }
            repeat(80){feed(3.0,-1.5,6.0)}
            repeat(15){feed(3.0,-1.5,0.0)}
            val rest=tracker.point
            for (i in 1..600) assertEquals(rest,feed(3+i*.0004,-1.5+i*.00025,2.0))
            val resumed=feed(3.265,-1.35,5.0)
            assertTrue(resumed.x>=rest.x && resumed.x-rest.x<.003)
            assertEquals(rest.y,resumed.y,.0001)
            repeat(90){feed(4.24,-1.35,6.0)}
            assertEquals(rest.x+1/(24*.65),tracker.point.x,.001)
        }
    }
    @Test fun repeatedStartsAndStopsKeepTheAbsoluteCenterAndCrossingKeepsTheLandingPoint() {
        val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort)
        var t=1_000_000_000L
        fun feed(x:Double,rate:Double) {
            t+=5_000_000L
            tracker.rate(t,Rates(rate,0.0),2.0)
            tracker.update(t,turn(x))
        }
        repeat(15) { i ->
            repeat(8) { feed(i*.4+(it+1)*.05,10.0) }
            repeat(40) { feed((i+1)*.4,0.0) }
        }
        repeat(80) { feed(0.0,-15.0) }
        checkPoint(tracker.point,.5,.5,.001)
        val entry=AimPoint(.01,.35)
        assertTrue(tracker.reanchor(turn(12.0),entry))
        repeat(90) { feed(12.0,0.0) }
        assertEquals(entry,tracker.point)
        repeat(80) { feed(13.0,5.0) }
        checkPoint(tracker.point,.01+1.0/24,.35,.001)
    }
    @Test fun movingOntoButtonThenHoldingSettlesAcrossTremorPhases() {
        for (level in listOf(AimStability.NORMAL,AimStability.STRONG)) for (phase in 0..9) {
            val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort,stability=level)
            var rest:AimPoint?=null
            repeat(400) { i ->
                val t=i*PI/100+phase*.013
                val travel=min(1.0,i/60.0)
                val pose=turn(5*travel+.1*(.78*sin(9*t)+.22*sin(3*t)),
                    -2*travel+.1*(.85*cos(10*t)+.15*sin(3.5*t)))
                val p=tracker.update(1_000_000_000+i*5_000_000L,pose)
                if (i==140) rest=p
                if (i>140) assertEquals(rest,p)
            }
            checkPoint(tracker.point,.5+5.0/24,.5-2.0/14,.004)
        }
    }
    // 同步回放旋转矢量和陀螺仪。只喂姿态会漏掉角速度不断越过死区的情况。
    private fun replay(hz:Int,level:AimStability,response:AimResponse?=null,sample:(Double)->AimPoint):List<AimPoint> {
        val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort,.65,level)
        var last=sample(0.0)
        return (0 until 3*hz).map { i ->
            val t=1_000_000_000L+i*1_000_000_000L/hz
            val p=sample(i.toDouble()/hz)
            val v=(p-last)*hz.toDouble()
            last=p
            tracker.rate(t,Rates(v.x,-v.y),2.0)
            tracker.update(t,turn(p.x,p.y),response)
        }
    }

    private fun shake(s:Double)=AimPoint(
        .072*sin(2*PI*8.3*s)+.025*sin(2*PI*3.1*s+.7)+.016*sin(2*PI*15*s),
        .066*sin(2*PI*10.3*s+.4)+.027*cos(2*PI*2.4*s)+.015*sin(2*PI*18*s))

    @Test fun fineAimUsesRelativeGainAt120PercentInLogicalScreenPoints() {
        for ((width,height) in listOf(1728 to 1117,1920 to 1080,2560 to 1440)) {
            for (speed in listOf(.75,1.2,1.5)) for (rate in listOf(5.0,10.0,-10.0)) {
                val response=AimResponse(AimMetrics(0x8200,width,height,1.0,1.0),2.0,speed)
                val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort)
                val relative=HidPointerMapper()
                var start=AimPoint.ZERO
                var dx=0.0
                for (i in 0..52) {
                    val t=1_000_000_000L+i*5_000_000L
                    val a=rate*i/200
                    tracker.rate(t,Rates(rate,-rate),2.0)
                    val p=tracker.update(t,turn(a,a),response)
                    val step=relative.update(MotionPacket(i,i*5L,(rate/200).toFloat(),0f))
                    if (i==32) start=p
                    if (i>32) dx+=step.dx
                }
                val move=tracker.point-start
                assertEquals(dx*speed,move.x*width,.03)
                assertEquals(dx*speed,move.y*height,.03)
            }
        }
    }

    @Test fun uniformAimHoldsStillAndCalibratedAimKeepsAllFiveTargets() {
        val response=AimResponse(AimMetrics(0x8200,1728,1117,1.0,1.0),2.0)
        for (hz in listOf(100,200)) {
            val held=replay(hz,AimStability.NORMAL,response) { s ->
                AimPoint(1.8,-1.0)*((s-.3)*3).coerceIn(0.0,1.0)+shake(s)
            }
            assertEquals(1,held.drop(hz*13/10).distinct().size)
            for ((i,corner) in AimMap.comfort.corners.withIndex()) {
                val path=replay(hz,AimStability.NORMAL) { s ->
                    corner*(.65*((s-.25)/.25).coerceIn(0.0,1.0)*(1-(s-1.0)/.65).coerceIn(0.0,1.0))
                }
                val end=AimMap.targets[i]
                checkPoint(path[hz*9/10],end.x,end.y,.0001)
                checkPoint(path.last(),.5,.5,.0001)
                assertTrue(path.take(hz*9/10).zipWithNext().all { (a,b) -> (b-end).length <= (a-end).length+1e-7 })
            }
        }
    }

    @Test fun constantTurnsKeepRelativeSpeedFromCenterToEveryEdge() {
        val metrics=AimMetrics(0x8200,1728,1117,1.0,1.0)
        val response=AimResponse(metrics,2.0)
        for (hz in listOf(100,200)) for (rate in listOf(5.0,10.0,20.0,30.0,40.0)) {
            val relative=HidPointerMapper()
            relative.update(MotionPacket(0,0,0f,0f))
            val expected=relative.update(MotionPacket(1,1000L/hz,(rate/hz).toFloat(),0f)).dx*1.2
            for (axis in listOf(AimPoint(1.0,0.0),AimPoint(-1.0,0.0),AimPoint(0.0,1.0),AimPoint(0.0,-1.0))) {
                val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort,.65)
                val span=if (axis.x!=0.0) metrics.width else metrics.height
                var reached=false
                for (i in 0..hz*18) {
                    val t=1_000_000_000L+i*1_000_000_000L/hz
                    val v=axis*rate
                    tracker.rate(t,Rates(v.x,-v.y),2.0)
                    val previous=tracker.point
                    val p=tracker.update(t,turn(v.x*i/hz,v.y*i/hz),response)
                    if ((p-AimPoint.CENTER).length>=.5) { reached=true;break }
                    if (i>hz/5) assertEquals("匀速转动 $rate 在 $p 不应变速",expected,(p-previous).length*span,.002)
                }
                assertTrue(reached)
            }
        }
    }

    @Test fun outwardMotionCrossesTheEdgeButReverseStartsAtTheVisibleCursor() {
        val response=AimResponse(AimMetrics(0x8200,1920,1080,1.0,1.0),2.0)
        val single=response.move(AimPoint.ZERO,AimPoint(.1,0.0),.01)
        var p=AimPoint(1.0,.4)
        repeat(40) { p=response.move(p,AimPoint(.1,0.0),.01) }
        assertNull(AimEdge.beyond(p))
        repeat(6) { p=response.move(p,AimPoint(.1,0.0),.01) }
        assertEquals(AimEdge.RIGHT,AimEdge.beyond(p))
        checkPoint(response.move(p,AimPoint(-.1,0.0),.01),1-single.x,.4)
        assertEquals(p,response.move(p,AimPoint(-10.0,0.0),.5))

        val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort)
        assertTrue(tracker.reanchor(turn(15.0),AimPoint(.01,.4)))
        for (i in 0..80) {
            val time=1_000_000_000L+i*5_000_000L
            tracker.rate(time,Rates(10.0,0.0),2.0)
            tracker.update(time,turn(15.0+.05*i),response)
            if (i==0) checkPoint(tracker.point,.01,.4)
        }
        assertTrue(tracker.point.x in .035.. .045)
        assertEquals(.4,tracker.point.y,1e-6)
    }

    @Test fun uniformAimDoesNotReplayMotionAfterAnInterruptionOrReverseAtTheYawWrap() {
        val response=AimResponse(AimMetrics(0x8200,1920,1080,1.0,1.0),2.0)
        val tracker=AimTracker(AimOrigin.from(turn(0.0))!!,AimMap.comfort)
        tracker.update(1_000_000_000L,turn(0.0),response)
        checkPoint(tracker.update(1_500_000_000L,turn(178.0),response),.5,.5)
        for (i in 1..140) {
            val before=tracker.point
            val p=tracker.update(1_500_000_000L+i*5_000_000L,turn(178.0+i*.05),response)
            assertTrue(p.x>=before.x && p.x-before.x<.003)
        }
        assertTrue(tracker.point.x>.55)
    }

    @Test fun steadyHorizontalAndVerticalSweepsKeepTheOtherAxisStill() {
        for (hz in listOf(100,200)) for (axis in listOf(AimPoint(1.0,0.0),AimPoint(0.0,1.0))) {
            val path=replay(hz,AimStability.NORMAL) { s -> axis*((s-.3).coerceIn(0.0,.5)*7.0)+shake(s) }
            val sideways=path.subList(hz*4/10,hz*8/10).map { it.cross(axis) }
            assertTrue("滑动时垂直方向不能跟着抖",sideways.max()-sideways.min()<.001)
            assertTrue("滑动中必须跟手",abs((path[hz*6/10].x-.5)*15.6-axis.x*2.1)<.32)
            assertTrue(abs((path[hz*6/10].y-.5)*9.1-axis.y*2.1)<.32)
        }
    }

    @Test fun deliberateDiagonalStaysOnItsLineWhileBothAxesMove() {
        val line=AimPoint(cos(PI/6),sin(PI/6))
        for (hz in listOf(100,200)) {
            val path=replay(hz,AimStability.NORMAL) { s -> line*((s-.30).coerceIn(0.0,.56)*6)+shake(s) }
            val error=path.subList(hz*45/100,hz*82/100).map { p ->
                AimPoint((p.x-.5)*15.6,(p.y-.5)*9.1).cross(line)
            }
            assertTrue("斜向偏差 "+(error.max()-error.min()),error.max()-error.min()<.080)
        }
    }

    @Test fun intermittentGyroPeaksAtRestDontKeepWakingThePointer() {
        for(hz in listOf(100,200)) for(level in listOf(AimStability.NORMAL,AimStability.STRONG)) {
            val path=replay(hz,level) { s ->
                AimPoint(4.0,-2.0)*((s-.3)*2).coerceIn(0.0,1.0)+shake(s)*1.35
            }
            assertEquals("停住后坐标应锁定",1,path.drop(hz*13/10).distinct().size)
            checkPoint(path.last(),.5+4/15.6,.5-2/9.1,.006)
        }
    }

    @Test fun aFastSweepNeverPullsBackWhenThePhoneStops() {
        for (speed in listOf(10.0,27.0,37.0,50.0)) {
            // 同时覆盖完整采样起步和两帧之间起步。后一种可能有不到一个像素的首帧被死区滤掉。
            for (start in listOf(.30,.55-5/speed)) {
                val path=replay(200,AimStability.NORMAL) { s ->
                    AimPoint(((s-start)*speed).coerceIn(0.0,5.0),0.0)
                }
                assertTrue("快速抬手停下时不能回拉",path.zipWithNext().all { (a,b) -> b.x>=a.x-1e-8 })
                checkPoint(path.last(),.5+5/15.6,.5,if(start==.30) 1e-6 else 1.0/2560)
            }
        }
    }

    @Test fun aCleanStopLandsOnTargetAndTheNextMoveDoesNotJump() {
        val path=replay(200,AimStability.NORMAL) { s ->
            AimPoint((s-.30).coerceIn(0.0,.50)*6+(s-1.6).coerceIn(0.0,.2)*4,0.0)
        }
        checkPoint(path[202],.5+3/15.6,.5,.0002)
        assertTrue(path[321].x-path[320].x < .002)
        checkPoint(path.last(),.5+3.8/15.6,.5,.0002)
    }
}
