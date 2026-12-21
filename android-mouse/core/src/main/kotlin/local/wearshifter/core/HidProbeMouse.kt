package local.wearshifter.core

/** F0 专用鼠标描述符；没有键盘、多媒体或传感器接线。sendReport 的 ID 单独传，不放入负载。 */
object HidProbeMouse {
    const val REPORT_ID = 1
    const val DISCOVERABLE_SECONDS = 300
    const val PROXY_TIMEOUT_MILLIS = 8_000L
    const val MOVE_INTERVAL_MILLIS = 700L
    const val MOVE_STEPS = 3
    const val MOVE_X = 80
    val descriptor: ByteArray get() = intArrayOf(
        0x05, 0x01,       // Generic Desktop
        0x09, 0x02,       // Mouse
        0xA1, 0x01,       // Application
        0x85, REPORT_ID,
        0x09, 0x01, 0xA1, 0x00, // Pointer / Physical
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, // Buttons 1..3
        0x15, 0x00, 0x25, 0x01,
        0x75, 0x01, 0x95, 0x03, 0x81, 0x02,
        0x75, 0x05, 0x95, 0x01, 0x81, 0x03, // Padding
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, // X/Y
        0x16, 0x01, 0x80, 0x26, 0xFF, 0x7F, // -32767..32767
        0x75, 0x10, 0x95, 0x02, 0x81, 0x06, // Signed16 / Relative
        0xC0, 0xC0
    ).map { it.toByte() }.toByteArray()

    fun report(dx: Int = 0, dy: Int = 0, boot: Boolean = false): ByteArray {
        // F0 始终全部按键抬起。Boot Mouse 使用无ID的3字节格式，报告模式是5字节。
        if (boot) return byteArrayOf(0, dx.coerceIn(-127, 127).toByte(), dy.coerceIn(-127, 127).toByte())
        require(dx in -32767..32767 && dy in -32767..32767)
        return byteArrayOf(0, dx.toByte(), (dx shr 8).toByte(), dy.toByte(), (dy shr 8).toByte())
    }
}
