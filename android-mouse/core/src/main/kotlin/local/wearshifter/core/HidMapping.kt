package local.wearshifter.core

import kotlin.math.abs
import kotlin.math.min

data class PixelDelta(val dx: Double=0.0,val dy: Double=0.0)
/** 按Swift PointerMapper同一算法、UInt32毫秒回绕和首包规则移植。 */
class HidPointerMapper {
    var deadzone = HidTuning.defaultDeadzone
    var slowGain = HidTuning.slowGain
    var fastGain = HidTuning.fastGain
    var fastSpeed = HidTuning.fastSpeed
    var accelerationEnabled=HidTuning.defaultAccelerationEnabled
    var accelerationStrength=HidTuning.defaultAccelerationStrength
    var sensitivity=HidTuning.defaultSensitivity
    var invertX=false;var invertY=false
    var maxGap=HidTuning.maxMotionGap
    private var lastTimeMillis: Long?=null
    fun reset(){lastTimeMillis=null}
    fun update(packet:MotionPacket):PixelDelta {
        val previous=lastTimeMillis;lastTimeMillis=packet.timeMillis
        if(previous==null)return PixelDelta()
        val dt=((packet.timeMillis-previous) and 0xffffffffL)/1000.0
        if(dt<=0 || dt>maxGap)return PixelDelta()
        val x=axis(packet.yawDegrees.toDouble(),dt);val y=axis(packet.pitchDegrees.toDouble(),dt)
        return PixelDelta(if(invertX)-x else x,if(invertY)y else -y)
    }
    internal fun axis(degrees:Double,dt:Double):Double {
        if(!degrees.isFinite())return 0.0
        val speed=abs(degrees)/dt
        if(speed<=deadzone)return 0.0
        val blend=if(accelerationEnabled)min(speed/fastSpeed,1.0)*accelerationStrength else 0.0
        return (if(degrees<0)-1 else 1)*(speed-deadzone)*dt*(slowGain+(fastGain-slowGain)*blend)*sensitivity
    }
}
data class HidSettings(val sensitivity:Double=HidTuning.defaultSensitivity,val deadzone:Double=HidTuning.defaultDeadzone,val acceleration:Boolean=HidTuning.defaultAccelerationEnabled,val strength:Double=HidTuning.defaultAccelerationStrength,
                       val dragPrecision:Boolean=HidTuning.defaultDragPrecisionEnabled,val invertX:Boolean=false,val invertY:Boolean=false,val scrollSpeed:Double=HidTuning.defaultScrollSpeed,val invertScroll:Boolean=false) {
    fun configure(mapper:HidPointerMapper){mapper.sensitivity=sensitivity;mapper.deadzone=deadzone;mapper.accelerationEnabled=acceleration;mapper.accelerationStrength=strength;mapper.invertX=invertX;mapper.invertY=invertY}
    fun pointer(x:Double,y:Double,leftHeld:Boolean):PixelDelta {
        if(!x.isFinite()||!y.isFinite())return PixelDelta()
        return drag(PixelDelta(x*sensitivity*(if(invertX)-1 else 1),y*sensitivity*(if(invertY)-1 else 1)),leftHeld)
    }
    fun drag(delta:PixelDelta,leftHeld:Boolean):PixelDelta {
        val scale=if(dragPrecision&&leftHeld)HidTuning.dragSensitivityRatio else 1.0
        return PixelDelta(delta.dx*scale,delta.dy*scale)
    }
    fun storedValues():Map<String,Any> = mapOf("hidSensitivity" to sensitivity,"hidDeadzone" to deadzone,"hidAcceleration" to acceleration,"hidStrength" to strength,"hidDragPrecision" to dragPrecision,"hidInvertX" to invertX,"hidInvertY" to invertY,"hidScrollSpeed" to scrollSpeed,"hidInvertScroll" to invertScroll)
    companion object {
        fun restored(values:Map<String,*>):HidSettings {
            val d=HidSettings()
            fun number(key:String,fallback:Double)=(values[key] as? Number)?.toDouble()?:fallback
            fun flag(key:String,fallback:Boolean)=values[key] as? Boolean?:fallback
            return HidSettings(number("hidSensitivity",d.sensitivity),number("hidDeadzone",d.deadzone),flag("hidAcceleration",d.acceleration),number("hidStrength",d.strength),flag("hidDragPrecision",d.dragPrecision),flag("hidInvertX",false),flag("hidInvertY",false),number("hidScrollSpeed",d.scrollSpeed),flag("hidInvertScroll",false)).sanitized()
        }
    }
    fun sanitized()=copy(sensitivity=sensitivity.takeIf{it in HidTuning.sensitivityChoices}?:HidTuning.defaultSensitivity,
        deadzone=deadzone.takeIf{it in HidTuning.deadzoneChoices}?:HidTuning.defaultDeadzone,strength=strength.takeIf{it in HidTuning.accelerationStrengthChoices}?:HidTuning.defaultAccelerationStrength,
        scrollSpeed=scrollSpeed.takeIf{it in HidTuning.scrollSpeedChoices}?:HidTuning.defaultScrollSpeed)
}
class HidScrollMapper {
    private var verticalRemainder=0.0;private var horizontalRemainder=0.0
    fun reset(){verticalRemainder=0.0;horizontalRemainder=0.0}
    fun update(vertical:Int,horizontal:Int,speed:Double,inverted:Boolean):Pair<Int,Int> {
        if(!speed.isFinite() || speed<=0){reset();return Pair(0,0)}
        val factor=speed*(if(inverted)-1 else 1)
        fun axis(delta:Int,remainder:Double):Pair<Int,Double> {
            val value=delta*factor+remainder
            val result=value.coerceIn(Int.MIN_VALUE.toDouble(),Int.MAX_VALUE.toDouble()).toInt()
            return Pair(result,if(value>=Int.MIN_VALUE && value<=Int.MAX_VALUE)value-result else 0.0)
        }
        val v=axis(vertical,verticalRemainder);val h=axis(horizontal,horizontalRemainder)
        verticalRemainder=v.second;horizontalRemainder=h.second;return Pair(v.first,h.first)
    }
}
/** 单次恢复周期覆盖代理/注册/连接；只有完整成功才清零，失败三次后必须显式重试。 */
class HidRecoveryBudget(private val maximum:Int=3) {
    var attempts=0;private set
    var reason:String?=null;private set
    val blocked get()=attempts>=maximum && reason!=null
    fun begin():Boolean{if(attempts>=maximum)return false;attempts++;reason=null;return true}
    fun failed(message:String){reason=message}
    fun succeeded(){attempts=0;reason=null}
    fun retry(){succeeded()}
}
enum class ConnectionMethod { DEDICATED,HID;companion object{fun restored(value:String?)=entries.firstOrNull{it.name==value}?:DEDICATED} }
