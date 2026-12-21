package local.wearshifter.core

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/** 一条品牌型号可与其他型号共用同一段码表。只保留稳定的型号标识供下次恢复。 */
data class IrProfile(val id:String, val type:String, val brand:String, val models:String,
                     val fahrenheit:Boolean, val offset:Int, val size:Int) {
    val brandKey = normalize(brand).let { if (it=="mi" && type=="streaming") "xiaomi" else it }
    val searchKey = normalize(models)
    val codeLocation = if(id.startsWith("photo:")) -offset.toLong()-1 else offset.toLong()
    companion object {
        fun normalize(text:String) = text.lowercase().filter(Char::isLetterOrDigit)
        fun catalog(lines:Sequence<String>):List<IrProfile> = lines.filter { it.isNotBlank() }.map {
            val parts=it.split('\t')
            require(parts.size==7)
            IrProfile(parts[0],parts[1],parts[2],parts[3],parts[4]=="F",parts[5].toInt(),parts[6].toInt())
        }.toList()
    }
}

class IrPulse(val hz:Int, val pattern:IntArray) {
    init {
        require(hz in 20000..60000 && pattern.size in 1..8192)
        require(pattern.all { it>0 } && pattern.sumOf { it.toLong() } < 2_000_000L)
    }
}

data class ClimatePoint(val key:String, val mode:String, val temperature:Double, val fan:String, val swing:String) {
    companion object {
        fun parse(key:String):ClimatePoint {
            val parts=key.split('|')
            require(parts.size==4)
            return ClimatePoint(key,parts[0],parts[1].toDouble(),parts[2],parts[3])
        }
    }
}

data class IrSetting(val key:String="", val power:Boolean=false)
data class IrChange(val setting:IrSetting, val signals:List<IrPulse>)

/** 空调按整机状态选帧，其他设备按单个按键选帧。不存在的组合不对外提供。 */
class IrRemote(val profile:IrProfile, private val signals:Map<String,IrPulse>) {
    val climate = profile.type=="ac"
    val buttons = signals.keys.filterNot { '|' in it }
    val points = signals.keys.filter { '|' in it && ':' !in it }.map(ClimatePoint::parse)
    val modes = points.map { it.mode }.distinct()
    val initial = if (climate) {
        val target = if (profile.fahrenheit) 78.0 else 26.0
        val first = points.minWith(compareBy({it.mode!="cool"}, {abs(it.temperature-target)},
            {it.fan!="auto"}, {it.swing !in listOf("fixed","off","stop","static")}))
        IrSetting(first.key,false)
    } else IrSetting()
    val probe = if (climate) "on" else listOf("menu","vol_down","speed","bright_up","home","power","ok")
        .firstOrNull { it in buttons } ?: buttons.first()

    fun point(setting:IrSetting) = points.firstOrNull { it.key==setting.key } ?: points.firstOrNull { it.key==initial.key }
    fun options(p:ClimatePoint) = points.filter { it.mode==p.mode }
    private fun nextPoint(p:ClimatePoint, key:String):ClimatePoint? {
        val same=options(p)
        fun cycle(items:List<String>,current:String):String = items[(items.indexOf(current)+1)%items.size]
        val choices = when(key) {
            "mode" -> points.filter { it.mode==cycle(modes,p.mode) }
            "fan" -> same.filter { it.fan==cycle(same.map { it.fan }.distinct(),p.fan) }
            "swing" -> same.filter { it.swing==cycle(same.map { it.swing }.distinct(),p.swing) }
            "plus","minus" -> {
                val value = if (key=="plus") same.filter { it.temperature>p.temperature }.minOfOrNull { it.temperature }
                    else same.filter { it.temperature<p.temperature }.maxOfOrNull { it.temperature }
                same.filter { it.temperature==value }
            }
            "on","off" -> return p
            else -> return null
        }
        val target = p.temperature.takeIf { it!=0.0 } ?: if (profile.fahrenheit) 78.0 else 26.0
        return choices.minWithOrNull(compareBy({abs(it.temperature-target)}, {it.fan!=p.fan}, {it.swing!=p.swing}))
    }

    fun command(setting:IrSetting, key:String):IrChange? {
        if (!climate) return signals[key]?.let { IrChange(setting,listOf(it)) }
        val p=point(setting) ?: return null
        val next=nextPoint(p,key) ?: return null
        val power=key!="off"
        val pulse=signals[next.key+":"+key] ?: signals[if (power) next.key else "off"] ?: return null
        val start=if (power && (!setting.power || key=="on")) signals["on"] else null
        return IrChange(IrSetting(next.key,power), listOfNotNull(start,pulse))
    }

    companion object {
        fun decode(profile:IrProfile, bytes:ByteArray):IrRemote {
            require(bytes.size==profile.size)
            val map=linkedMapOf<String,IrPulse>()
            DataInputStream(InflaterInputStream(ByteArrayInputStream(bytes)).buffered()).use { input ->
                var pulses=0
                while (true) {
                    val hi=input.read()
                    if (hi<0) break
                    val len=(hi shl 8)+input.readUnsignedByte()
                    require(len in 1..255)
                    val key=ByteArray(len).also(input::readFully).decodeToString()
                    val hz=input.readInt()
                    val count=input.readUnsignedShort()
                    pulses+=count
                    require(count<=8192 && pulses<=5_000_000)
                    map[key]=IrPulse(hz,IntArray(count) { input.readInt() })
                }
            }
            require(map.isNotEmpty())
            return IrRemote(profile,map)
        }
    }
}
