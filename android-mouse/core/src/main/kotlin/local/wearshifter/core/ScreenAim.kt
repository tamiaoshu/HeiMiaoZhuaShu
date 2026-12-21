package local.wearshifter.core

import kotlin.math.*

data class AimPoint(val x: Double, val y: Double) {
    operator fun plus(p: AimPoint) = AimPoint(x+p.x, y+p.y)
    operator fun minus(p: AimPoint) = AimPoint(x-p.x, y-p.y)
    operator fun times(s: Double) = AimPoint(x*s, y*s)
    fun cross(p: AimPoint) = x*p.y-y*p.x
    val length get() = hypot(x,y)
    fun bounded() = AimPoint(x.coerceIn(0.0,1.0), y.coerceIn(0.0,1.0))
    companion object {
        val ZERO = AimPoint(0.0,0.0)
        val CENTER = AimPoint(.5,.5)
    }
}

/** Android 旋转矢量的四元数，将设备方向旋转到同一世界坐标系。 */
class AimPose private constructor(val v: Vector3, val w: Double) {
    fun rotate(p: Vector3, inverse: Boolean = false): Vector3 {
        val t = v.cross(p)*2.0
        return p + t*(if (inverse) -w else w) + v.cross(t)
    }
    fun distance(other: AimPose): Double {
        val dot = abs(v.dot(other.v) + w*other.w).coerceIn(0.0,1.0)
        return Math.toDegrees(2*acos(dot))
    }
    fun average(other: AimPose, n: Int): AimPose {
        val sign = if (v.dot(other.v) + w*other.w < 0) -1.0 else 1.0
        val sum = v*n.toDouble() + other.v*sign
        return of(sum.x,sum.y,sum.z,w*n + other.w*sign)!!
    }
    companion object {
        fun of(x: Double, y: Double, z: Double, w: Double): AimPose? {
            val v = Vector3(x,y,z)
            val length = sqrt(v.dot(v) + w*w)
            if (!length.isFinite() || length < .001) return null
            return AimPose(v*(1/length),w/length)
        }
    }
}

/** 只在建立中心时取一次手机横轴的水平投影。之后不在平握/竖握间切轴。 */
class AimOrigin private constructor(private val right: Vector3, private val forward: Vector3, private val ray: Vector3) {
    fun angles(pose: AimPose): AimPoint {
        val direction = pose.rotate(ray)
        return AimPoint(Math.toDegrees(atan2(direction.dot(right),direction.dot(forward))),
            -Math.toDegrees(asin(direction.z.coerceIn(-1.0,1.0))))
    }
    companion object {
        fun from(pose: AimPose): AimOrigin? {
            val axis = pose.rotate(Vector3(1.0,0.0,0.0))
            val horizontal = Vector3(axis.x,axis.y,0.0)
            if (horizontal.length < .35) return null
            val right = horizontal.normalized()
            val forward = Vector3(-right.y,right.x,0.0)
            return AimOrigin(right, forward, pose.rotate(forward,inverse=true))
        }
    }
}

/** 四角与中心组成四个连续三角形。左右、上下可不对称，保留握姿歪斜产生的交叉项。 */
class AimMap private constructor(val corners: List<AimPoint>) {
    private fun transform(p: AimPoint, from: List<AimPoint>, to: List<AimPoint>): AimPoint {
        for (i in 0..3) {
            val j = (i+1)%4
            val area = from[i].cross(from[j])
            val a = p.cross(from[j])/area
            val b = from[i].cross(p)/area
            if (a >= -1e-8 && b >= -1e-8) return to[i]*a + to[j]*b
        }
        return AimPoint.ZERO
    }
    fun project(angle: AimPoint) = projectUnclamped(angle).bounded()
    internal fun projectUnclamped(angle: AimPoint) = AimPoint.CENTER+transform(angle,corners,offsets)
    fun inverse(point: AimPoint) = transform(point-AimPoint.CENTER,offsets,corners)
    fun encode() = corners.joinToString(",") { "${it.x},${it.y}" }
    companion object {
        val targets = listOf(AimPoint(0.0,0.0), AimPoint(1.0,0.0), AimPoint(1.0,1.0), AimPoint(0.0,1.0))
        private val offsets = targets.map { it-AimPoint.CENTER }
        val comfort = AimMap(offsets.map { AimPoint(it.x*24,it.y*14) })
        fun inCorner(i: Int, p: AimPoint): Boolean =
            p.x*sign(offsets[i].x) in 3.0..78.0 && p.y*sign(offsets[i].y) in 1.8..65.0
        fun create(corners: List<AimPoint>): AimMap? {
            if (corners.size!=4 || corners.indices.any { !inCorner(it,corners[it]) }) return null
            for (i in 0..3) {
                val a=corners[i]; val b=corners[(i+1)%4]; val c=corners[(i+2)%4]
                if ((b-a).cross(c-b)<=0 || a.cross(b) < .15*a.length*b.length) return null
            }
            return AimMap(corners.toList())
        }
        fun decode(value: String?): AimMap? {
            val values = value?.split(",")?.map { it.toDoubleOrNull() ?: return null } ?: return null
            return if (values.size==8) create(values.chunked(2).map { AimPoint(it[0],it[1]) }) else null
        }
    }
}

data class AimResult(val origin: AimOrigin, val map: AimMap?)

/** 采样只保存在本轮草稿中。最后一次回到中心通过复核，才交付新范围。 */
class AimCapture(val full: Boolean, private val range: AimMap = AimMap.comfort, private val scale: Double = 1.0,
                 initialCenter: AimOrigin? = null) {
    private var origin: AimOrigin? = if (full) initialCenter else null
    // 预览用于找点，优先跟手，独立于控制页的防抖设置。
    private var previewTracker = origin?.let { AimTracker(it,range,scale,AimStability.LIGHT) }
    val preview get() = previewTracker?.point
    var step = if (origin==null) 0 else 1
        private set
    var result: AimResult? = null
        private set
    var progress = 0
        private set
    var hint: String? = null
        private set
    var manual = false
        private set
    private val corners = mutableListOf<AimPoint>()
    private var first: AimPose? = null
    private var mean: AimPose? = null
    private var count = 0
    private var start = 0L
    private var last = 0L
    private var settleUntil = 0L

    private fun reset(reason: String? = null) {
        first=null; mean=null; count=0; progress=0; hint=reason
    }
    fun restartSample() { reset(); last=0L; settleUntil=0L; manual=false }
    fun useCurrentCorner() {
        if (step !in 1..4 || result!=null) return
        restartSample()
        manual=true
    }
    fun back() {
        if (step == 0) return
        if (step == 1) {
            origin=null
            previewTracker=null
        } else {
            corners.removeAt(corners.lastIndex)
            if (step==5) previewTracker=AimTracker(origin!!,range,scale,AimStability.LIGHT)
        }
        step--
        restartSample()
    }

    fun observe(nanos: Long, pose: AimPose) {
        if (result != null || nanos <= last) return
        // 预览与稳定采样相互独立。移动、刚换目标或方向不对时也必须持续可见。
        val cursor=previewTracker?.update(nanos,pose)
        if (last==0L) settleUntil=nanos+300_000_000L
        if (nanos-last > 100_000_000L) reset()
        last=nanos
        if (nanos < settleUntil) return
        if (step==0 && AimOrigin.from(pose)==null) return reset("请保持手机左右两侧大致水平")
        if (step in 1..4) {
            if (!AimMap.inCorner(step-1,origin!!.angles(pose))) return reset("请将金色指针移向亮起的角")
            if (!manual && (cursor!!-AimMap.targets[step-1]).length > .055) {
                return reset("继续移向亮角，或点「记录此角」自定幅度")
            }
        }
        if (step==5) {
            val angle=origin!!.angles(pose)
            val dx = min(2.0,corners.minOf { abs(it.x) }*.20)
            val dy = min(1.6,corners.minOf { abs(it.y) }*.24)
            if (abs(angle.x)>dx || abs(angle.y)>dy) return reset("请回到最初的中心方向")
        }
        if (first?.let { it.distance(pose) > .48 } == true) reset()
        if (count == 0) { start=nanos; first=pose }
        hint=null
        mean=mean?.average(pose,count) ?: pose
        count++
        progress=((nanos-start)/25_000_000L).coerceAtMost(20).toInt()
        if (progress < 20 || count < 8) return
        val stable = mean!!
        if (step==0 || step==5) {
            val ref=AimOrigin.from(stable) ?: return reset("请把手机摆正")
            if (!full || step==5) {
                result=AimResult(ref,if (full) AimMap.create(corners)!! else null)
                return
            }
            origin=ref
            previewTracker=AimTracker(ref,range,scale,AimStability.LIGHT)
        } else {
            val point=origin!!.angles(stable)
            if (!AimMap.inCorner(step-1,point)) return reset()
            val previous=corners.lastOrNull()
            if (previous!=null && previous.cross(point) < .15*previous.length*point.length ||
                step==4 && AimMap.create(corners+point)==null) {
                return reset("四角范围有重叠，请重新对准或退回上一步")
            }
            corners.add(point)
            if (step==4) previewTracker=AimTracker(origin!!,AimMap.create(corners)!!,stability=AimStability.LIGHT)
        }
        step++
        restartSample()
    }
}

enum class AimStability(val hold: Double, val smoothing: Double) {
    LIGHT(.080,.041), NORMAL(.086,.048), STRONG(.115,.062)
}

/** 取相隔约半个手颤周期的两次姿态抵消往复摆动。两轴共用采样时刻和混合比例，
 * 避免斜向转动时两个方向的延迟不同。大幅甩动逐渐改用最新姿态。 */
private class AimTravel(level:AimStability) {
    private data class Sample(val time:Long,val point:AimPoint,var distance:Double=0.0)
    private val history=ArrayDeque<Sample>()
    private val interval=when(level) {
        AimStability.LIGHT -> 42_000_000L
        AimStability.NORMAL -> 55_000_000L
        AimStability.STRONG -> 60_000_000L
    }
    fun reset()=history.clear()
    fun update(time:Long,raw:AimPoint):AimPoint {
        if(history.isNotEmpty() && time<=history.last().time) return history.last().point
        val target=time-interval
        while(history.size>1 && history[1].time<=target) history.removeFirst()
        if(history.isNotEmpty() && time-history.last().time>150_000_000L) reset()
        history.addLast(Sample(time,raw))
        val earlier=history.first()
        val before=if(earlier.time>=target) earlier.point else {
            val next=history[1]
            earlier.point+(next.point-earlier.point)*((target-earlier.time).toDouble()/(next.time-earlier.time))
        }
        val delta=before-raw
        // 快移后的旧位置退出窗口前不要加回它的权重，否则急停会回拉。
        history.last().distance=delta.length
        val blend=(1.85-history.maxOf { it.distance }).coerceIn(0.0,1.0)
        return raw+delta*(.5*blend)
    }
}

/** 两个方向独立判断起步、停手。角度单位为度，时间常数单位为秒。 */
private class SteadyAxis(private val level:AimStability) {
    private var last=0L
    private var previous=0.0
    private var lastBrisk=0L
    private var quietMean=0.0
    private var quietCount=0
    private var trend=0.0
    private var mean=0.0
    private var reference=0.0
    private var quietSince=0L
    private var locked=true
    private var filtered=0.0
    var position=0.0
        private set

    fun reset(at:Double=0.0) { last=0L;position=at }

    fun update(time:Long,input:Double,travel:Double,active:Boolean):Double {
        if(time<=last) return position
        val dt=(time-last)*1e-9
        val first=last==0L || dt>.15
        last=time
        if(first) {
            lastBrisk=time
            previous=input
            trend=input
            mean=input
            locked=true
            if(active && abs(input-position)>level.hold*3) position=input
            filtered=position
            return position
        }

        // 手颤每次转向都会短暂减速。只有持续平稳后才启用微调阈值。
        if(abs(input-previous)>1.45*dt) lastBrisk=time
        previous=input
        val fine=time-lastBrisk>150_000_000L
        val hold=if(fine) level.hold*.21 else level.hold
        val tau=if(fine) level.smoothing*.32 else level.smoothing
        trend+=(input-trend)*(1-exp(-dt/tau))
        mean+=(trend-mean)*(1-exp(-dt/(tau*.55)))
        if(locked) {
            val nudged=abs(mean-position)>hold
            val turning=abs(travel-position)>level.hold*1.44
            if(!active || !(nudged || turning)) return position
            locked=false
            quietCount=0
            quietSince=time
            reference=mean
        }

        // 转向时允许快速跟进，停车时先追到最后一个有效角度，再锁定。
        val fast=((abs(travel-position)-.38)/.65).coerceIn(0.0,1.0)
        val follow=level.smoothing*.12*(1-fast)+.004*fast
        val alpha=1-exp(-dt/follow)
        filtered+=(travel-filtered)*alpha
        position+=(filtered-position)*alpha
        if(abs(mean-reference)>hold*.80) {
            quietSince=time
            reference=mean
            quietCount=0
        }
        quietMean+=(trend-quietMean)/(++quietCount)
        if((!active && abs(input-position)<.001 && abs(input-travel)<.001) || time-quietSince>=110_000_000L) {
            locked=true
            position=if(abs(input-position)<.001) input else quietMean
            filtered=position
        }
        return position
    }
}

/** 全屏复用相对移动的角速度曲线。位置只用于切屏和裁剪，不参与速度计算。 */
class AimResponse(val metrics:AimMetrics?, val deadzone:Double, val speed:Double=DEFAULT_SPEED,
                  val hid:HidSettings?=null) {
    companion object { const val DEFAULT_SPEED=1.2 }
    private val mapper=HidPointerMapper().also {
        it.deadzone=deadzone
        it.sensitivity=metrics?.sensitivity ?: HidTuning.defaultSensitivity
        it.accelerationStrength=metrics?.acceleration ?: HidTuning.defaultAccelerationStrength
        hid?.configure(it)
    }
    private fun axis(previous:Double, angle:Double, dt:Double, span:Int):Double {
        val step=mapper.axis(angle,dt)*speed/span
        // 越界的部分只供 AimEdge 判断跨屏。转回来时直接从可见边界出发。
        val start=when {
            previous>1 && step<0 -> 1.0
            previous<0 && step>0 -> 0.0
            else -> previous
        }
        return start+step
    }
    internal fun move(previous:AimPoint, delta:AimPoint, dt:Double):AimPoint {
        if (dt<=0 || dt>.15) return previous
        // 旧接收端没有通告尺寸，按常用的 1080p 画布估算。
        return AimPoint(axis(previous.x,delta.x,dt,metrics?.width ?: 1920),
                        axis(previous.y,delta.y,dt,metrics?.height ?: 1080))
    }
}

/** 以当前姿态重算校准坐标，速度调整仅在控制时启用。离合时保持原落点。 */
class AimTracker @JvmOverloads constructor(private var origin: AimOrigin, val map: AimMap, val scale: Double = 1.0,
                                          val stability: AimStability = AimStability.NORMAL) {
    private var offset=AimPoint.ZERO
    // 通过离合改变握姿后落点可能不在中心，需要重新采中心。
    val calibratedCenter get() = origin.takeIf { offset==AimPoint.ZERO }
    private val travel=AimTravel(stability)
    private val horizontal=SteadyAxis(stability)
    private val vertical=SteadyAxis(stability)
    private var drift=AimPoint.ZERO
    private var lastStill:AimPoint?=null
    private var gyroAt=0L
    private var yawUntil=0L
    private var pitchUntil=0L
    private var previousTime=0L
    var unbounded=AimPoint.CENTER
        private set
    var point=AimPoint.CENTER
        private set
    fun adjusted(newScale:Double, level:AimStability):AimTracker {
        if (scale==newScale && stability==level) return this
        return AimTracker(origin,map,newScale,level).also {
            it.offset=offset
            it.point=point
            it.drift=drift
            it.unbounded=unbounded
            it.horizontal.reset(horizontal.position)
            it.vertical.reset(vertical.position)
        }
    }
    fun reanchor(pose: AimPose, landing:AimPoint=point): Boolean {
        origin = AimOrigin.from(pose) ?: return false
        point=landing.bounded()
        unbounded=point
        offset = map.inverse(point)
        drift=AimPoint.ZERO
        lastStill=null
        gyroAt=0L; yawUntil=0L; pitchUntil=0L; previousTime=0L
        travel.reset(); horizontal.reset(); vertical.reset()
        return true
    }

    // 复用相对模式的双轴角速度与死区。旋转矢量有慢漂，不能单靠角度差判断静止。
    fun rate(time:Long, rates:Rates, deadzone:Double) {
        if (time<=gyroAt || !rates.yaw.isFinite() || !rates.pitch.isFinite()) return
        gyroAt=time
        if (abs(rates.yaw)>deadzone) yawUntil=time+35_000_000L
        if (abs(rates.pitch)>deadzone) pitchUntil=time+35_000_000L
    }
    @JvmOverloads fun update(time: Long, pose: AimPose, response:AimResponse?=null): AimPoint {
        if (time<=previousTime) return point
        val dt=if (previousTime==0L) 0.0 else (time-previousTime)*1e-9
        previousTime=time
        val actual=origin.angles(pose)
        val fresh=gyroAt>0 && time-gyroAt in -40_000_000L..100_000_000L
        val movingX=!fresh || time<=yawUntil
        val movingY=!fresh || time<=pitchUntil
        if (!movingX && !movingY) {
            // 仅在两轴都停下时消除漂移，避免把斜向移动中较慢的那一轴当作偏差扣掉。
            lastStill?.let { drift+=it-actual }
            lastStill=actual
        } else lastStill=null
        val effective=actual+drift
        val yaw=when {
            // 匀速指向可以连续转过 ±180°，防止角度回绕被误认成整圈的反向甩动。
            response!=null -> horizontal.position+Math.IEEEremainder(effective.x-horizontal.position,360.0)
            effective.x>180 -> effective.x-360
            effective.x< -180 -> effective.x+360
            else -> effective.x
        }
        val oldX=horizontal.position
        val oldY=vertical.position
        val motion=travel.update(time,AimPoint(yaw,effective.y))
        val filtered=AimPoint(horizontal.update(time,yaw,motion.x,movingX),vertical.update(time,effective.y,motion.y,movingY))
        if(filtered.x==oldX && filtered.y==oldY) return point
        unbounded=if (response!=null) response.move(unbounded,filtered-AimPoint(oldX,oldY),dt)
                  else map.projectUnclamped(filtered*(1.0/scale)+offset)
        point=unbounded.bounded()
        return point
    }
}
