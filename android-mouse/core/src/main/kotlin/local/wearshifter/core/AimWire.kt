package local.wearshifter.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** 已配对 Mac 在 HELLO 或刷新确认之前逐屏通告。高位与旧 HELLO 序号分开。 */
data class AimDisplay(val id: Int, val builtIn: Boolean) {
    companion object {
        fun notice(sequence: Int, status: Int): AimDisplay? =
            if (sequence in 0x8000..0xffff && status in 0x48..0x49) AimDisplay(sequence,status==0x48) else null
    }
}

enum class AimStep(val code: Int) {
    POINT(0), CENTER(1), TOP_LEFT(2), TOP_RIGHT(3), BOTTOM_RIGHT(4), BOTTOM_LEFT(5), VERIFY(6),
    HIDE(7), DISPLAYS(8), QUICK_CENTER(9), PREVIEW(10), SELECT_SCREEN(11);
    val streamsPosition get() = this==POINT || this==PREVIEW
}

/** 只有越过校准范围一小段才请求跨屏，正常点到边缘和角落仍停在本屏。 */
enum class AimEdge(val flag:Int) {
    LEFT(2), RIGHT(3), TOP(4), BOTTOM(5);
    companion object {
        fun beyond(p:AimPoint):AimEdge? = when {
            p.y in 0.0..1.0 && p.x < -.035 -> LEFT
            p.y in 0.0..1.0 && p.x > 1.035 -> RIGHT
            p.x in 0.0..1.0 && p.y < -.035 -> TOP
            p.x in 0.0..1.0 && p.y > 1.035 -> BOTTOM
            else -> null
        }
    }
}

/** Mac 逻辑点数和相对指针曲线。与落点成对传递，切屏时不能沿用另一屏的尺寸。 */
data class AimMetrics(val screen:Int, val width:Int, val height:Int, val sensitivity:Double, val acceleration:Double) {
    companion object {
        fun decode(bytes:ByteArray):AimMetrics? {
            if (bytes.size!=7) return null
            val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun word()=data.short.toInt() and 65535
            val id=word()
            val width=word()
            val height=word()
            val code=(data.get().toInt() and 255)-0xa0
            if (id>=0x8000 || width<2 || height<2 || code !in 0..19) return null
            val sensitivity=HidTuning.sensitivityChoices[code shr 2]
            val boost=code and 3
            return AimMetrics(id or 0x8000,width,height,sensitivity,
                if (boost==0) 0.0 else HidTuning.accelerationStrengthChoices[boost-1])
        }
    }
}

data class AimCursor(val screen:Int,val point:AimPoint,val deadzone:Double,val metrics:AimMetrics?=null) {
    companion object {
        fun decode(bytes:ByteArray,metrics:AimMetrics?=null):AimCursor? {
            if (bytes.size!=7) return null
            val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun word()=data.short.toInt() and 65535
            val id=word()
            val point=AimPoint(word()/65535.0,word()/65535.0)
            val zone=(data.get().toInt() and 255)/10.0
            return if (id>=0x8000 && zone in HidTuning.deadzoneChoices)
                AimCursor(id,point,zone,metrics?.takeIf { it.screen==id }) else null
        }
    }
}

/** 16 字节的事件 v1。只发送目标屏和归一化坐标，手机姿态及校准表均留在手机。 */
data class AimFrame(val screen: Int, val step: AimStep, val natural: Boolean=false, val x: Int=0, val y: Int=0,
                    val previewStep: Int=0, val progress: Int=0, val watchDisplays:Boolean=false,
                    val watchCursor:Boolean=false, val edge:AimEdge?=null) {
    init {
        require(if (step==AimStep.DISPLAYS) screen==0 else screen in 0x8000..0xffff)
        require(if (step==AimStep.DISPLAYS) !natural else !watchDisplays)
        require(!watchCursor || watchDisplays)
        require(edge==null || (step==AimStep.POINT && !natural && when(edge) {
            AimEdge.LEFT -> x==0
            AimEdge.RIGHT -> x==65535
            AimEdge.TOP -> y==0
            AimEdge.BOTTOM -> y==65535
        }))
        require(x in 0..65535 && y in 0..65535)
        require(step.streamsPosition || x==0 && y==0)
        require(if (step==AimStep.PREVIEW) !natural && previewStep in 1..5 && progress in 0..20
                else previewStep==0 && progress==0)
    }
    fun write(b: ByteBuffer) {
        // 预览专用标记：高 3 位是当前目标序号，低 5 位是停稳进度，避免旧目标迟到串帧。
        val flag=when {
            step==AimStep.PREVIEW -> (previewStep shl 5) or progress
            edge!=null -> edge.flag
            watchCursor -> 2
            natural || watchDisplays -> 1
            else -> 0
        }
        b.put(step.code.toByte()).put(flag.toByte()).putShort(screen.toShort())
            .putShort(x.toShort()).putShort(y.toShort())
    }
    companion object {
        const val TYPE=8
        const val UNAVAILABLE=0x4a
        const val PREVIEW_SUPPORTED=0x4b
        const val DISPLAYS_CHANGED=0x4c
        const val CURSOR_SUPPORTED=0x4d
        fun point(screen: Int, p: AimPoint) = AimFrame(screen,AimStep.POINT,
            x=(p.x*65535).roundToInt(),y=(p.y*65535).roundToInt())
        fun preview(screen: Int, p: AimPoint, step: Int, progress: Int) = AimFrame(screen,AimStep.PREVIEW,
            x=(p.x*65535).roundToInt(),y=(p.y*65535).roundToInt(),previewStep=step,progress=progress)
        fun read(b: ByteBuffer): AimFrame? {
            if (b.remaining()!=8) return null
            val code=b.get().toInt()
            val step=AimStep.entries.firstOrNull { it.code==code } ?: return null
            val flag=b.get().toInt() and 255
            val preview=step==AimStep.PREVIEW
            val edge=if (step==AimStep.POINT && flag in 2..5) AimEdge.entries[flag-2] else null
            if (!preview && flag>1 && edge==null && !(step==AimStep.DISPLAYS && flag==2)) return null
            return runCatching { AimFrame(b.short.toInt() and 65535,step,step!=AimStep.DISPLAYS && flag==1,
                b.short.toInt() and 65535,b.short.toInt() and 65535,
                if(preview) flag ushr 5 else 0,if(preview) flag and 31 else 0,
                watchDisplays=step==AimStep.DISPLAYS && flag in 1..2,
                watchCursor=step==AimStep.DISPLAYS && flag==2,edge=edge) }.getOrNull()
        }
    }
}
