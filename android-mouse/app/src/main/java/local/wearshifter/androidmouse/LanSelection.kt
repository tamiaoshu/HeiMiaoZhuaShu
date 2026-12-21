package local.wearshifter.androidmouse

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import androidx.compose.runtime.*
import androidx.core.content.edit
import local.wearshifter.core.*

internal class LanSelection(context: Context, private val preferences: SharedPreferences, private val handler: Handler) {
    private val local = LocalNetwork(context)
    private var generation = 0
    var saved by mutableStateOf(preferences.getString("networkPin",null)?.let { pin ->
        LanComputer(preferences.getString("networkIp",null) ?: return@let null,
            preferences.getString("networkName",null) ?: "Windows",pin,preferences.getBoolean("networkFromPc",false))
    })
        private set
    var found by mutableStateOf<List<LanComputer>>(emptyList())
        private set
    var scanning by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    fun save(pc: LanComputer?) {
        preferences.edit {
            putString("networkIp",pc?.address)
            putString("networkName",pc?.name)
            putString("networkPin",pc?.fingerprint)
            putBoolean("networkFromPc",pc?.fromPc==true)
        }
        saved=pc
    }

    fun cancel() {
        generation++
        scanning=false
        notice=null
    }

    fun scan(onResult: (List<LanComputer>)->Unit = {}) {
        if (scanning) return
        val current=++generation
        scanning=true
        notice=null
        Thread({
            val result=runCatching { local.discover() }
            handler.post {
                if (current!=generation) return@post
                scanning=false
                found=result.getOrDefault(emptyList())
                notice = when (val cause=result.exceptionOrNull()) {
                    is LanProblem -> cause.message
                    is SecurityException -> "请允许应用访问局域网"
                    null -> if (found.isEmpty()) "没有发现电脑，可输入接收端显示的 IP" else null
                    else -> "搜索失败，请用下方 IP 手动连接"
                }
                onResult(found)
            }
        },"Mouse-discovery").apply { isDaemon=true; start() }
    }
}
