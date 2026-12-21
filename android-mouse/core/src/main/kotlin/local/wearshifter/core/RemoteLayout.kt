package local.wearshifter.core

import kotlin.math.roundToInt

/** 7405 外观线索：蓝色制冷、黄色制热、右上圆形电源键，三者上方有深色屏幕。
 * 输入为已缩小的照片。不把单个黄色按键或纯色背景当成遥控器。 */
object RemoteLayout {
    fun resemblesSkyworth(width:Int,height:Int,pixels:IntArray):Boolean {
        if(width<32 || height<32 || pixels.size!=width*height) return false
        val map=ByteArray(pixels.size)
        for((i,c) in pixels.withIndex()) {
            val r=(c shr 16) and 255
            val g=(c shr 8) and 255
            val b=c and 255
            map[i]=when {
                b>70 && b-r>31 && b-g>10 && g>r -> 1
                r>90 && g>72 && minOf(r,g)-b>32 && r-g in -22..105 -> 2
                maxOf(r,g,b)<155 -> 3
                else -> 0
            }
        }
        fun at(x:Int,y:Int)=if(x in 0 until width && y in 0 until height) map[y*width+x].toInt() else -1
        for(y in 8 until height-2 step 2) for(x in 2 until width-2 step 2) {
            if(at(x,y)!=1 || at(x-1,y)!=1 || at(x+1,y)!=1) continue
            for(d in 5..minOf(width/3,height/3) step 2) {
                if(x+2*d>=width || y<2*d) break
                for(slope in -2..2) {
                    val dy=slope*d/6
                    fun sample(u:Double,v:Double)=at(x+(u*d-v*dy).roundToInt(),y+(v*d+u*dy).roundToInt())
                    if(sample(1.0,0.0)!=2 || sample(1.94,-.91)!=2) continue
                    if(sample(1.9,0.0) in 1..2 || sample(1.0,-.95) in 1..2) continue
                    if(sample(.15,0.0)!=1 || sample(.92,.1)!=2 || sample(1.82,-.88)!=2) continue
                    if(sample(.44,-2.8)==3 && sample(1.48,-2.8)==3 && sample(1.0,-2.3)==3) return true
                }
            }
        }
        return false
    }
}
