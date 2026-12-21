package local.wearshifter.core

private val names=mapOf(
    "gree" to "格力", "midea" to "美的", "haier" to "海尔", "hisense" to "海信", "xiaomi" to "小米",
    "aux" to "奥克斯", "changhong" to "长虹", "skyworth" to "创维", "kongka" to "康佳", "konka" to "康佳",
    "hualing" to "华凌", "samsung" to "三星", "sony" to "索尼", "philips" to "飞利浦", "panasonic" to "松下",
    "toshiba" to "东芝", "sharp" to "夏普", "mitsubishi" to "三菱", "mitsubishielectric" to "三菱电机",
    "mitsubishiheavy" to "三菱重工", "hitachi" to "日立", "daikin" to "大金", "kelon" to "科龙",
    "zhigao" to "志高", "chunlan" to "春兰", "galanz" to "格兰仕", "rowa" to "乐华", "panda" to "熊猫",
    "epson" to "爱普生", "benq" to "明基", "apple" to "苹果", "dyson" to "戴森", "aimate" to "艾美特",
    "airmate" to "艾美特", "acer" to "宏碁", "viewsonic" to "优派", "fujitsu" to "富士通", "sanyo" to "三洋",
    "carrier" to "开利", "aucma" to "澳柯玛", "electrolux" to "伊莱克斯", "whirlpool" to "惠而浦",
    "amoi" to "夏新", "chigo" to "志高", "supor" to "苏泊尔", "pioneer" to "先锋", "yamaha" to "雅马哈",
    "denon" to "天龙", "bose" to "博士", "lenovo" to "联想", "huawei" to "华为", "honor" to "荣耀",
    "letv" to "乐视", "joyoung" to "九阳", "changling" to "长岭", "nvc" to "雷士", "opple" to "欧普"
)
val IrProfile.chineseName get()=names[brandKey] ?: brand
val IrProfile.label get()=if (brandKey in names) "$chineseName  $brand" else brand
val IrProfile.modelText get()=models.take(80)
private val popular=listOf("gree","midea","haier","hisense","tcl","xiaomi","epson","apple","skyworth",
    "aux","changhong","sony","samsung","panasonic","hualing","kelon","daikin","philips","benq","lg")

/** 同一品牌先试一个不重复的码表。找不到品牌时跨品牌去重，先覆盖常用方案。 */
class IrBrands(items:List<IrProfile>) {
    private val grouped=items.groupBy { it.brandKey }.values.sortedWith(compareBy<List<IrProfile>>(
        { popular.indexOf(it.first().brandKey).let { i -> if(i<0) 100 else i } }, { it.first().brandKey }))
    val all=grouped.flatten().groupBy { it.codeLocation }.values.sortedByDescending { it.size }.map { it.first() }
    fun filter(text:String):List<List<IrProfile>> {
        val normalized=IrProfile.normalize(text)
        // 7405 是 vivo 的外观索引，只用于找候选，不作为红外码表编号。
        val q=if(grouped.firstOrNull()?.first()?.type=="ac" &&
            normalized in setOf("7405","id7405","创维7405","skyworth7405","创维空调","创维空调遥控器")) "skyworth" else normalized
        return grouped.mapNotNull { group ->
            val first=group.first()
            val matches=if(q.isEmpty() || q in first.brandKey || q in IrProfile.normalize(first.chineseName)) group
                else group.filter { q in it.searchKey || q in it.brandKey+it.searchKey ||
                    q in IrProfile.normalize(it.chineseName)+it.searchKey }
            matches.distinctBy { it.codeLocation }.takeIf { it.isNotEmpty() }
        }
    }

    /** 先按可核对的整段型号和品牌匹配。外观只能推荐，不能代替实际试键。 */
    fun fromPhoto(text:String,skyworthLayout:Boolean):List<List<IrProfile>> {
        val normalized=IrProfile.normalize(text)
        val tokens=text.lowercase().split(Regex("[^a-z0-9]+")).toSet()
        val result=grouped.mapNotNull { group ->
            val first=group.first()
            val model=group.filter { p -> p.models.split(" / ").any {
                val code=IrProfile.normalize(it)
                code.length>=5 && code.any(Char::isDigit) && code in normalized
            } }
            val brand=listOf(first.brandKey,IrProfile.normalize(first.chineseName)).any { name ->
                if(name.any { it.code>127 }) name.length>=2 && name in normalized
                else name.length>=2 && (name in tokens || (name.length>=4 && name in normalized))
            }
            val choices=when {
                model.isNotEmpty() -> model
                brand -> group
                else -> return@mapNotNull null
            }
            (if(model.isNotEmpty()) 0 else 1) to choices.distinctBy { it.codeLocation }
        }.sortedBy { it.first }.map { it.second }
        if(result.isNotEmpty()) return result
        return if(grouped.firstOrNull()?.first()?.type=="ac" && (skyworthLayout || "id7405" in normalized))
            filter("skyworth") else emptyList()
    }
}
