package local.wearshifter.core

enum class AimMapping { UNIFORM, COMFORT, NATURAL }

/** 老版本的五点表可直接读取。曾用同一键保存自然模式开关和角度字符串，按类型兼容。 */
data class AimProfile(val host:String, val display:Int) {
    val key="aim.v1.$host.$display"
    val modeKey="$key.useNatural"
    val uniformKey="$key.uniform"
    fun mapping(values:Map<String,*>)=when {
        values[uniformKey]!=false -> AimMapping.UNIFORM
        natural(values) -> AimMapping.NATURAL
        else -> AimMapping.COMFORT
    }
    fun rangeKey(natural:Boolean) = "$key.${if (natural) "natural" else "comfort"}"
    fun natural(values:Map<String,*>) = values[modeKey] as? Boolean ?: when(val old=values[rangeKey(true)]) {
        is Boolean -> old
        is String -> AimMap.decode(old)!=null
        else -> false
    }
    fun map(values:Map<String,*>, natural:Boolean) = AimMap.decode(values[rangeKey(natural)] as? String)
    fun known(values:Map<String,*>, natural:Boolean=natural(values)):Boolean =
        map(values,natural)!=null || (!natural && values["${rangeKey(false)}.used"]==true)
    fun scale(values:Map<String,*>)=(values["$key.scale"] as? Float)?.takeIf { it.isFinite() }?.coerceIn(.65f,1.5f) ?: 1f
    fun stability(values:Map<String,*>) = AimStability.entries.firstOrNull { it.name==values["$key.stability"] }
        ?: AimStability.NORMAL
}

/** 同一台电脑可有多种屏幕组合。暂时拔掉外接屏不能抹掉双屏时的选择。 */
class AimLayout(val host:String, val displays:List<AimDisplay>) {
    val key="aim.layout.$host."+displays.map { it.id }.sorted().joinToString(".")
    val preferredKey="aim.screen.$host"
    fun canResume(values:Map<String,*>, selected:AimDisplay?):Boolean {
        if (selected==null || selected !in displays || values["aim.paused.$host"]==true) return false
        // 旧版只做过快速回中的用户可能仅有选屏记录，没有四角数据。
        return selected.id==values[preferredKey] || AimProfile(host,selected.id).known(values)
    }
    fun choose(values:Map<String,*>, previous:List<AimDisplay> = emptyList()):AimDisplay? {
        fun known(d:AimDisplay)=AimProfile(host,d.id).known(values)
        return displays.find { it.id==values[key] }
            ?: displays.find { previous.isNotEmpty() && it !in previous && known(it) }
            ?: displays.find { it.id==values[preferredKey] }
            ?: displays.find(::known)
            ?: displays.firstOrNull()
    }
}

/** 旋转矢量监听重启后，基准方向可能改变。只取本次短时间内的稳定握姿，不复用旧的绝对角度。 */
class AimStart {
    private var began=0L
    private var first:AimPose?=null
    private var average:AimPose?=null
    private var start=0L
    private var last=0L
    private var count=0
    fun sample(time:Long, pose:AimPose):AimOrigin? {
        if (time<=last) return null
        if (began==0L) began=time
        // 已开始转动时也能立即接管，不要求使用者一直等到完全静止。
        if (time-began>=450_000_000L) return AimOrigin.from(pose)
        if (time-last>100_000_000L || first?.let { it.distance(pose)>.85 } != false) {
            start=time
            count=0
            first=pose
            average=null
        }
        last=time
        average=average?.average(pose,count) ?: pose
        count++
        if (time-start<150_000_000L || count<5) return null
        return AimOrigin.from(average!!)
    }
}
