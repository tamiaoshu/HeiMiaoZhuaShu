package local.wearshifter.core

import kotlin.math.sqrt
import kotlin.math.roundToInt

/** 只在同一模型、同一预处理下比较。分数用于排序，不是匹配成功概率。 */
data class RemoteSample(val file:String,val type:String,val brand:String,val model:String,
                        val profileId:String,val vector:ByteArray,val personal:Boolean=false,
                        val suggestedId:String="") {
    val key=IrProfile.normalize(brand)
    val modelKey=IrProfile.normalize(model)
    val density=sqrt(vector.sumOf { it.toDouble()*it })
    fun similarity(input:ByteArray):Double {
        if(input.size!=vector.size || density==0.0) return 0.0
        var product=0
        var sum=0
        for (i in input.indices) {
            val a=input[i].toInt()
            sum+=a*a
            product+=a*vector[i]
        }
        return if(sum==0) 0.0 else product/(density*sqrt(sum.toDouble()))
    }
    companion object {
        const val size=1024
        fun quantize(values:FloatArray):ByteArray {
            require(values.size==size)
            val norm=sqrt(values.sumOf { it.toDouble()*it }).coerceAtLeast(.00000001)
            return ByteArray(size) { (values[it]/norm*512).roundToInt().coerceIn(-127,127).toByte() }
        }
        fun catalog(rows:Sequence<String>,bytes:ByteArray):List<RemoteSample> {
            val pictures=rows.filter { it.isNotBlank() }.mapIndexed { i,row ->
                val p=row.split('\t')
                require(p.size==6)
                RemoteSample(p[0],p[1],p[2],p[3],p[5],bytes.copyOfRange(i*size,(i+1)*size))
            }.toList()
            require(bytes.size==pictures.size*size)
            return pictures
        }
    }
}

data class PhotoChoice(val sample:RemoteSample?,val options:List<IrProfile>,val reason:String,val score:Double)

class RemoteGallery(val catalog:List<IrProfile>,val pictures:List<RemoteSample>) {
    val profiles=catalog.associateBy { it.id }
    private val categories=catalog.groupBy { it.type }.mapValues { IrBrands(it.value) }
    private val byBrand=catalog.groupBy { it.brandKey }
    private val terms=mapOf(
        "ac" to listOf("空调","制冷","制热","送风","扫风","除湿","airconditioner"),
        "tv" to listOf("电视机","电视遥控","电视频道","television"),
        "projector" to listOf("投影","projector","梯形校正"),
        "streaming" to listOf("电视盒子","网络盒子","tvbox"), "stb" to listOf("机顶盒","settopbox"),
        "fan" to listOf("电风扇","风扇","电扇"),"air_purifier" to listOf("净化器","airpurifier"),
        "audio" to listOf("音响","功放","amplifier"),"light" to listOf("灯光","灯具","灯泡","吸顶灯"),
        "disc" to listOf("蓝光","dvd","bluray"),"vacuum" to listOf("扫地","吸尘器","vacuum"))
    // 批量导入保留单张识别的首选顺序。推荐和本人试键确认的记录分开，后者总是优先。
    fun preferred(s:RemoteSample):IrProfile?=profiles[s.profileId] ?:
        profiles[s.suggestedId]?.takeIf { it.type==s.type && it.brandKey==s.key }
    fun options(s:RemoteSample):List<IrProfile> {
        val exact=preferred(s)
        val same=byBrand[s.key].orEmpty().filter { it.type==s.type }
        return (listOfNotNull(exact)+same).distinctBy { it.codeLocation }
    }
    fun likelyType(text:String,layout:Boolean):String? {
        val t=IrProfile.normalize(text)
        return terms.entries.firstOrNull { (_,keys) -> keys.any { it in t } }?.key ?:
            if (layout || "id7405" in t) "ac" else null
    }

    fun recognize(text:String,layout:Boolean,embedding:ByteArray,selectedType:String?):List<PhotoChoice> {
        val normalized=IrProfile.normalize(text)
        val type=selectedType ?: likelyType(text,layout)
        val matches=mutableListOf<PhotoChoice>()
        for ((kind,brands) in categories) {
            if(type!=null && type!=kind) continue
            for (group in brands.fromPhoto(text,kind=="ac" && layout)) {
                val first=group.first()
                val h=when {
                    first.type=="ac" && first.brandKey=="skyworth" && (layout || "id7405" in normalized) -> "外观接近创维 7405 款"
                    group.size==1 && first.searchKey.length>=5 && first.searchKey in normalized -> "型号相符"
                    else -> "品牌相符"
                }
                matches+=PhotoChoice(null,group,h,if(h=="品牌相符") 1.06 else 1.3)
            }
        }
        val brandMatches=matches.map { it.options.first().brandKey }.toSet()
        for (s in pictures) {
            if(type!=null && type!=s.type && !(s.type=="other" && selectedType==null)) continue
            val sim=s.similarity(embedding)
            val model=s.modelKey.length>=4 && s.modelKey.any(Char::isDigit) && s.modelKey in normalized
            val brand=profiles[s.profileId]?.brandKey in brandMatches || s.key in brandMatches
            if(!model && !brand && sim<.48) continue
            if(!model && brand && sim<.42) continue
            if(!model && !brand && brandMatches.isNotEmpty() && sim<.80) continue
            val candidates=options(s)
            // 只有外观、没有信号的图也允许被找回，可继续手动选择并验证。
            val reason=when {
                candidates.isEmpty() -> "参考图 · 手动匹配"
                s.personal && s.profileId.isNotBlank() -> "已学过 · "+s.model
                model -> "型号相符"
                brand -> "同品牌 · 对照外观"
                else -> "外观相近 · 待试键"
            }
            val score=when {
                s.personal && s.profileId.isNotBlank() && sim>.88 -> 1.65+sim/10
                model -> 1.5+sim/10
                sim>.88 -> 1.32+sim/10
                s.personal && sim>.70 -> 1.14+sim/10
                brand -> sim+.28
                else -> sim
            }
            matches+=PhotoChoice(s,candidates,reason,if(candidates.isEmpty()) score-.18 else score)
        }
        return matches.sortedByDescending { it.score }.distinctBy {
            if(it.sample!=null) "pic:"+it.sample.file else "brand:"+it.options.first().id
        }.take(12)
    }
}
