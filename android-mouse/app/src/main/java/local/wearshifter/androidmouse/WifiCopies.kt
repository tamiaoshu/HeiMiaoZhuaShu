package local.wearshifter.androidmouse

import local.wearshifter.core.ClassicFrame
import local.wearshifter.core.ClassicWire
import java.io.ByteArrayOutputStream
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** 蓝牙只带完全相同的加密包。独立于 Wi-Fi 写入，拥塞时不积压旧位移。 */
internal class WifiCopies(private val writer: ScheduledExecutorService, private val send: (ByteArray) -> Unit) {
    private val buffer = ByteArrayOutputStream(320)
    private var scheduled = false
    private var closed = false

    @Synchronized fun append(wire: ByteArray) {
        if (closed) return
        if (buffer.size() > 270) buffer.reset()
        buffer.write(ClassicFrame(ClassicWire.WIFI_COPY, wire).encoded())
        if (scheduled) return
        scheduled = true
        writer.schedule({
            val group = synchronized(this) {
                scheduled = false
                if (closed) return@schedule
                buffer.toByteArray().also { buffer.reset() }
            }
            send(group)
        }, 9, TimeUnit.MILLISECONDS)
    }

    @Synchronized fun close() { closed = true; buffer.reset() }
}
