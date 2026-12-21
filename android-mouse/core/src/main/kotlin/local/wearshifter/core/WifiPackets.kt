package local.wearshifter.core

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class LinkPreference { AUTO, WIFI, BLUETOOTH;
    fun usesUsb(plugged: Boolean) = this == AUTO && plugged
    fun usesWifi(usbActive: Boolean) = this != BLUETOOTH && !usbActive
}

/** 只有当前连接的主机明确同意接管，才允许用加速通道替代系统 HID。 */
enum class HidPermission {
    UNKNOWN, AVAILABLE, UNAVAILABLE;

    fun routeToMac(accelerated: Boolean, fastLink: Boolean, busy: Boolean) =
        this == AVAILABLE && fastLink && (accelerated || !busy)

    companion object {
        fun fromReply(packet: EventPacket, status: Int, negotiated: Boolean): HidPermission? {
            val command = (packet.message as? EventMessage.Control)?.command ?: return null
            when (command) {
                ControlCommand.HELLO -> if (packet.sequence != ClassicWire.HID_HELLO_SEQUENCE) return null
                ControlCommand.RESUME, ControlCommand.HEARTBEAT_ACTIVE, ControlCommand.HEARTBEAT_PAUSED ->
                    if (!negotiated) return null
                else -> return null
            }
            return when (status) {
                0x42 -> AVAILABLE
                0x43 -> UNAVAILABLE
                else -> null
            }
        }
    }
}

/** 每次由已配对的蓝牙会话分发新密钥。双向独立计数，先验签再推进接收序号。 */
class WifiPackets(secret: ByteArray, private val phone: Boolean = true) {
    private val key = SecretKeySpec(secret, "AES")
    private val encrypt = Cipher.getInstance("AES/GCM/NoPadding")
    private val decrypt = Cipher.getInstance("AES/GCM/NoPadding")
    private var sent = 0L
    private var received = 0L
    init { require(secret.size == 32) }

    @Synchronized fun seal(body: ByteArray): ByteArray {
        require(body.size in 1..MAX_BODY && sent < Long.MAX_VALUE)
        val iv = ByteBuffer.allocate(12).putInt(if (phone) 1 else 2).putLong(++sent).array()
        encrypt.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return iv + encrypt.doFinal(body)
    }

    fun open(data: ByteArray): ByteArray? {
        if (data.size !in 29..(28 + MAX_BODY)) return null
        val buffer = ByteBuffer.wrap(data)
        if (buffer.int != (if (phone) 2 else 1)) return null
        val serial = buffer.long
        if (serial <= received) return null
        return try {
            decrypt.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
            decrypt.doFinal(data, 12, data.size - 12).also { received = serial }
        } catch (_: java.security.GeneralSecurityException) { null }
    }

    companion object {
        const val MAX_BODY = 17
        // 语音文字、连接协商和断开均留在原有可靠通道。
        fun allows(frame: ClassicFrame): Boolean {
            if (frame.kind == ClassicWire.MOTION) return frame.payload.size == 15
            if (frame.kind != ClassicWire.EVENT) return false
            val message = EventPacket.decode(frame.payload)?.message ?: return false
            // 刷新屏幕列表有多帧回复，校准指令也走可靠串流。高频坐标继续走加速通道。
            if (message is EventMessage.Aim) return message.frame.step.streamsPosition
            return message !is EventMessage.Voice && message != EventMessage.Control(ControlCommand.HELLO) &&
                message != EventMessage.Control(ControlCommand.DISCONNECT)
        }
    }
}
