package local.wearshifter.androidmouse

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import local.wearshifter.core.*
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.SecureRandom

/** 加速只绑定实际 Wi-Fi 网卡。只在完成蓝牙密钥验证后接受这个 Mac 的回复。 */
internal class WifiLink(private val context: Context, private val copies: WifiCopies) : Closeable {
    @Volatile private var assistUntil = 0L
    private val secret = ByteArray(32).also(SecureRandom()::nextBytes)
    private val packets = WifiPackets(secret)
    private val socket = DatagramSocket(null)
    private var lowLatency: WifiManager.WifiLock? = null
    @Volatile private var closed = false
    @Volatile var ready = false
        private set
    private data class Pending(val sequence: Int, val wire: ByteArray, val started: Long, var tries: Int = 0)
    @Volatile private var pending: Pending? = null

    @Suppress("DEPRECATION")
    private fun bind(): ByteArray {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.allNetworks.firstOrNull {
            val caps = manager.getNetworkCapabilities(it)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } ?: error("no-wifi")
        val address = manager.getLinkProperties(network)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress } ?: error("no-local-ip")
        network.bindSocket(socket)
        socket.bind(InetSocketAddress(address, 0))
        runCatching { socket.trafficClass = 0xb8 }
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            val lock = context.applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "AndroidMouse:motion")
            lock.acquire()
            synchronized(this) { if (closed) lock.release() else lowLatency = lock }
        }
        return ByteBuffer.allocate(38).put(address.address).putShort(socket.localPort.toShort()).put(secret).array()
    }

    fun listen(offer: (ByteArray) -> Unit, connected: (Boolean) -> Unit, ack: (Int, Int, Long) -> Unit) {
        offer(bind())
        val start = SystemClock.elapsedRealtime()
        socket.soTimeout = 90
        val data = ByteArray(64)
        val incoming = DatagramPacket(data, data.size)
        while (!closed) {
            if (!ready) check(SystemClock.elapsedRealtime() - start < 6500) { "no-mac" }
            incoming.length = data.size
            try { socket.receive(incoming) }
            catch (_: SocketTimeoutException) {
                if (!ready && socket.isConnected) transmit(packets.seal(byteArrayOf(0)))
                retryIfNeeded()
                continue
            }
            if (!incoming.address.isSiteLocalAddress) continue
            val body = packets.open(data.copyOf(incoming.length)) ?: continue
            when {
                !ready && body.contentEquals(byteArrayOf(0)) -> {
                    if (!socket.isConnected) socket.connect(incoming.socketAddress)
                    transmit(packets.seal(byteArrayOf(0)))
                }
                !ready && socket.isConnected && body.contentEquals(byteArrayOf(1)) -> {
                    ready = true
                    connected(lowLatency?.isHeld == true)
                }
                ready && body.contentEquals(byteArrayOf(2)) -> {
                    assistUntil = SystemClock.elapsedRealtime() + 2700L
                }
                ready && body.size == 4 && body[0].toInt() == ClassicWire.ACK -> {
                    val sequence = (body[1].toInt() and 255) or ((body[2].toInt() and 255) shl 8)
                    val request = pending ?: continue
                    if (sequence != request.sequence) continue
                    pending = null
                    ack(sequence, body[3].toInt() and 255, SystemClock.elapsedRealtime() - request.started)
                }
            }
        }
    }

    fun write(frame: ClassicFrame) {
        val bytes = packets.seal(byteArrayOf(frame.kind.toByte()) + frame.payload)
        if (frame.kind == ClassicWire.EVENT) {
            val event = requireNotNull(EventPacket.decode(frame.payload))
            if (event.requiresResponse) pending = Pending(event.sequence, bytes, SystemClock.elapsedRealtime())
        }
        transmit(bytes)
        if (SystemClock.elapsedRealtime() < assistUntil) copies.append(bytes)
    }

    fun pairedAck(sequence: Int) {
        if (pending?.sequence == sequence) pending = null
    }

    private fun transmit(bytes: ByteArray) {
        socket.send(DatagramPacket(bytes, bytes.size))
    }

    private fun retryIfNeeded() {
        // 仅一个可靠事件在途，超时只重送完全相同的密文。Mac 去重后回上次 ACK。
        val request = pending ?: return
        val elapsed = SystemClock.elapsedRealtime() - request.started
        check(elapsed < 620) { "ack-timeout" }
        if (request.tries < 3 && elapsed >= (75L shl request.tries)) {
            request.tries++
            transmit(request.wire)
        }
    }

    @Synchronized override fun close() {
        closed = true
        ready = false
        copies.close()
        socket.close()
        lowLatency?.let { if (it.isHeld) it.release() }
        lowLatency = null
    }
}
