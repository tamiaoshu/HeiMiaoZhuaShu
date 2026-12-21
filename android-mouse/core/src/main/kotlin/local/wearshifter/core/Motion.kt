package local.wearshifter.core

import kotlin.math.abs
import kotlin.math.sqrt

data class Vector3(val x: Double, val y: Double, val z: Double) {
    operator fun unaryMinus() = Vector3(-x, -y, -z)
    operator fun plus(other: Vector3) = Vector3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vector3) = this + -other
    operator fun times(scale: Double) = Vector3(x * scale, y * scale, z * scale)
    fun dot(other: Vector3) = x * other.x + y * other.y + z * other.z
    fun cross(other: Vector3) = Vector3(y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x)
    val length get() = sqrt(dot(this))
    val finite get() = x.isFinite() && y.isFinite() && z.isFinite()
    fun normalized() = this * (1.0 / length)
    companion object { val ZERO = Vector3(0.0, 0.0, 0.0) }
}

data class Rates(val yaw: Double, val pitch: Double)

/** 逐项移植 WatchMouseCore/WristMotion.swift，输入弧度/秒，输出度/秒。 */
class WristRateMapper(crownTowardHand: Boolean = true) {
    var handAxisSign = if (crownTowardHand) 1.0 else -1.0
    private var lastRight: Vector3? = null
    fun rates(rotation: Vector3, gravity: Vector3): Rates? {
        if (!(gravity.length > 0.1)) return null
        val up = -gravity.normalized()
        val hand = Vector3(handAxisSign, 0.0, 0.0)
        val horizontalHand = hand - up * hand.dot(up)
        val right = if (horizontalHand.length > 0.3) {
            horizontalHand.cross(up).normalized().also { lastRight = it }
        } else lastRight ?: return null
        return Rates(-rotation.dot(up) * 180 / Math.PI, rotation.dot(right) * 180 / Math.PI)
    }
}

/** 与 PhoneMouseCore 的握姿切换、迟滞阈值和坐标基保持一致。 */
class PhoneRateMapper {
    private var wrist = WristRateMapper()
    private var isFlat = false
    fun rates(rotation: Vector3, gravity: Vector3): Rates? {
        if (!rotation.finite || !gravity.finite || gravity.length <= 0.1) return null
        val normal = abs(gravity.normalized().z)
        val flat = if (isFlat) normal > 0.70 else normal > 0.85
        if (flat != isFlat) { isFlat = flat; wrist = WristRateMapper() }
        return wrist.rates(transformed(rotation), transformed(gravity))
    }
    private fun transformed(v: Vector3) = if (isFlat) Vector3(v.y, -v.x, v.z) else Vector3(-v.z, v.x, -v.y)
}

/** 安卓的重力读数指向支撑力方向、单位 m/s²；转换为 iOS 指向地面的 g。
 * 陀螺仪本身已经使用相同的右手设备坐标系和 rad/s，不翻转、不换算。
 * 此适配器也不依赖 Android，可直接在 JVM 上测试。
 */
object AndroidSensorAdapter {
    const val STANDARD_GRAVITY = 9.80665
    fun gravityToIOS(gravity: Vector3) = gravity * (-1 / STANDARD_GRAVITY)
    fun gyroToIOS(rotation: Vector3) = rotation
    fun seconds(timestampNanos: Long) = timestampNanos.toDouble() / 1_000_000_000.0
}

/** 原样复现 Swift 的采样积分与两样本一包。手机端不加滤波、死区或增益。 */
class PhoneMotionStream {
    private var mapper = PhoneRateMapper()
    private var accumulator = MotionAccumulator()
    private var lastTimestamp: Double? = null
    private var samplesSinceSend = 0
    // 高频通道不用凑齐两个样本。写入忙时仍累积角位移，不堆旧包。
    var singleSample = false
    private var nextSequence = 0
    fun add(timestamp: Double, rotation: Vector3, gravity: Vector3) {
        if (!timestamp.isFinite() || timestamp < 0) return
        val previous = lastTimestamp
        if (previous != null && timestamp <= previous) return
        val rates = mapper.rates(rotation, gravity)
        if (previous != null) {
            val dt = timestamp - previous
            if (dt < 0.1 && rates != null) accumulator.add(rates.yaw * dt, rates.pitch * dt)
        }
        lastTimestamp = timestamp
        samplesSinceSend++
    }
    fun takePacketIfReady(canSend: Boolean): MotionPacket? {
        var result: MotionPacket? = null
        sendIfReady(canSend) { result = it; true }
        return result
    }
    /** Android 即使不在写入中也可能返回 BUSY；只有 API 接受写入，才提交并清空累积。 */
    fun sendIfReady(canSend: Boolean, submit: (MotionPacket) -> Boolean): Boolean {
        val time = lastTimestamp ?: return false
        if (!canSend || samplesSinceSend < (if (singleSample) 1 else 2)) return false
        val millis = (time * 1_000).toLong() and 0xffff_ffffL
        val packet = accumulator.peek(millis).copy(sequence = nextSequence)
        if (!submit(packet)) return false
        accumulator.drain(millis)
        nextSequence = (nextSequence + 1) and 0xffff
        samplesSinceSend = 0
        return true
    }
    /** API 接受后异步回调失败时归还角增量；暂停、断连后不归还旧会话数据。 */
    fun restoreMotion(packet: MotionPacket) {
        accumulator.add(packet.yawDegrees.toDouble(), packet.pitchDegrees.toDouble())
        samplesSinceSend = maxOf(samplesSinceSend, 2)
    }
    fun reset() {
        mapper = PhoneRateMapper()
        accumulator = MotionAccumulator()
        lastTimestamp = null
        samplesSinceSend = 0
    }
}
