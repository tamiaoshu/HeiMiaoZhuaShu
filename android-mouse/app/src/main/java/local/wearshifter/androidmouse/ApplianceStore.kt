package local.wearshifter.androidmouse

import android.content.Context
import android.hardware.ConsumerIrManager
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import local.wearshifter.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class SavedAppliance(
    val profileId:String, val title:String, val setting:IrSetting, val id:String=UUID.randomUUID().toString()
)

/** 只保存用户确认的遥控器。两台同品牌设备可共享码表，各自记忆空调状态。 */
internal class ApplianceStore(context:Context) {
    private val assets=context.assets
    private val prefs=context.getSharedPreferences("home.remotes",Context.MODE_PRIVATE)
    private val emitter=context.getSystemService(ConsumerIrManager::class.java)
    var available=false
        private set
    private var ranges:List<IntRange> = emptyList()

    suspend fun catalog()=withContext(Dispatchers.IO) {
        available=runCatching { emitter?.hasIrEmitter()==true }.getOrDefault(false)
        if (available) ranges=runCatching {
            emitter?.carrierFrequencies.orEmpty().map { it.minFrequency..it.maxFrequency }
        }.getOrDefault(emptyList())
        listOf("profiles.tsv","vision/remotes.tsv").flatMap { file ->
            assets.open("infrared/$file").bufferedReader().useLines { IrProfile.catalog(it) }
        }
    }

    suspend fun load(p:IrProfile)=withContext(Dispatchers.IO) {
        val bytes=ByteArray(p.size)
        // 未压缩容器按偏移读取，只解开当前遥控器的帧，避免把整个码库载入内存。
        val pack=if (p.id.startsWith("photo:")) "vision/remotes.irpack" else "commands.irpack"
        assets.openFd("infrared/$pack").use { asset ->
            require(p.offset>=0 && p.size>0 && p.offset.toLong()+p.size<=asset.length)
            asset.createInputStream().use { input ->
                require(input.skip(p.offset.toLong())==p.offset.toLong())
                java.io.DataInputStream(input).readFully(bytes)
            }
        }
        IrRemote.decode(p,bytes)
    }

    suspend fun transmit(change:IrChange)=withContext(Dispatchers.IO) {
        val hardware=emitter ?: error("这台手机没有红外发射器")
        check(available) { "这台手机没有可用的红外发射器" }
        check(change.signals.all { pulse -> ranges.isEmpty() || ranges.any { pulse.hz in it } }) { "手机不支持此频率，请换一组" }
        for (pulse in change.signals) {
            currentCoroutineContext().ensureActive()
            hardware.transmit(pulse.hz,pulse.pattern)
        }
    }

    fun read():List<SavedAppliance> {
        val items=runCatching { JSONArray(prefs.getString("list","[]")) }.getOrElse { return emptyList() }
        return (0 until items.length()).mapNotNull { i ->
            runCatching {
                val o=items.getJSONObject(i)
                SavedAppliance(o.getString("profile"),o.getString("title"),
                    IrSetting(o.optString("key"),o.optBoolean("power")),o.getString("id"))
            }.getOrNull()
        }
    }
    fun write(items:List<SavedAppliance>) {
        val array=JSONArray()
        items.forEach { remote ->
            array.put(JSONObject().put("id",remote.id).put("profile",remote.profileId).put("title",remote.title)
                .put("key",remote.setting.key).put("power",remote.setting.power))
        }
        prefs.edit { putString("list",array.toString()) }
    }
}
