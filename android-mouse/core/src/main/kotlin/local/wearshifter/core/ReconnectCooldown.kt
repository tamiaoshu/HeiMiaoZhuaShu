package local.wearshifter.core

/** 定时器与扫描结果共用同一个失败冷却窗口，避免回调绕过重试间隔。 */
class ReconnectCooldown(private val delayMillis: Long = InputTuning.RECONNECT_MILLIS) {
    private var failedAt: Long? = null
    fun failed(now: Long) { failedAt = now }
    fun remainingMillis(now: Long): Long {
        val elapsed = failedAt?.let { (now - it).coerceAtLeast(0) } ?: return 0
        return (delayMillis - elapsed).coerceAtLeast(0)
    }
    fun reset() { failedAt = null }
}
