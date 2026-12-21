package local.wearshifter.core

/** 按住时脱开指针，只用松开前连续稳定的一段样本估算本次使用的零偏。 */
class GyroCalibration {
    private var bias = Vector3.ZERO
    private var start = 0L
    private var last = 0L
    private var mean = Vector3.ZERO
    private var count = 0
    private var variance = 0.0

    fun resetWindow() {
        start = 0L
        last = 0L
        mean = Vector3.ZERO
        count = 0
        variance = 0.0
    }

    fun observe(nanos: Long, rate: Vector3) {
        if (!rate.finite || rate.length > .025 || nanos <= last || nanos - last > 50_000_000L) {
            resetWindow()
            if (!rate.finite || rate.length > .025 || nanos <= 0) return
        }
        if (count == 0) start = nanos
        last = nanos
        val delta = rate - mean
        mean += delta * (1.0 / ++count)
        variance += delta.dot(rate - mean)
    }

    // 未稳定时仍完成握姿重置，但不把正在转动的角速度写成静止偏差。
    fun finish(now: Long): Boolean {
        val stable = count >= 20 && last - start >= 300_000_000L &&
            now - last in 0..80_000_000L && mean.length <= .012 && variance / count < .000025
        if (stable) bias = mean
        resetWindow()
        return stable
    }

    fun correct(rate: Vector3) = rate - bias
}
