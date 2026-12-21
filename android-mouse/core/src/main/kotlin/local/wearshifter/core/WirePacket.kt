package local.wearshifter.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

object WatchMouseBLE {
    const val SERVICE_UUID = "6E0F6A10-5B1C-4C7E-9B57-3A6C2D8F1A01"
    const val MOTION_CHARACTERISTIC_UUID = "6E0F6A11-5B1C-4C7E-9B57-3A6C2D8F1A01"
    const val EVENT_CHARACTERISTIC_UUID = "6E0F6A12-5B1C-4C7E-9B57-3A6C2D8F1A01"
    const val VOLUME_CHARACTERISTIC_UUID = "6E0F6A14-5B1C-4C7E-9B57-3A6C2D8F1A01"
}

/** WirePacket.swift 的 v1：UInt16、UInt32 通过掩码实现无符号回绕，浮点为 IEEE 754。 */
data class MotionPacket(val sequence: Int, val timeMillis: Long, val yawDegrees: Float, val pitchDegrees: Float) {
    fun encoded(): ByteArray = ByteBuffer.allocate(BYTE_COUNT).order(ByteOrder.LITTLE_ENDIAN)
        .put(VERSION.toByte()).putShort(sequence.toShort()).putInt(timeMillis.toInt())
        .putFloat(yawDegrees).putFloat(pitchDegrees).array()
    companion object {
        const val VERSION = 1
        const val BYTE_COUNT = 15
        fun decode(data: ByteArray): MotionPacket? {
            if (data.size != BYTE_COUNT || data[0].toInt() != VERSION) return null
            val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            buffer.get()
            return MotionPacket(buffer.short.toInt() and 0xffff, buffer.int.toLong() and 0xffff_ffffL, buffer.float, buffer.float)
        }
    }
}

class MotionAccumulator {
    private var yaw = 0.0
    private var pitch = 0.0
    private var sequence = 0
    fun add(yawDegrees: Double, pitchDegrees: Double) { yaw += yawDegrees; pitch += pitchDegrees }
    fun peek(timeMillis: Long) = MotionPacket(sequence, timeMillis, yaw.toFloat(), pitch.toFloat())
    fun drain(timeMillis: Long): MotionPacket = peek(timeMillis).also {
        yaw = 0.0; pitch = 0.0; sequence = (sequence + 1) and 0xffff
    }
}

class LossCounter {
    var received = 0; private set
    var lost = 0; private set
    private var last: Int? = null
    fun record(sequence: Int) {
        received++
        last?.let { previous ->
            val gap = (sequence - previous) and 0xffff
            if (gap > 1 && gap < 1_000) lost += gap - 1
        }
        last = sequence
    }
}
