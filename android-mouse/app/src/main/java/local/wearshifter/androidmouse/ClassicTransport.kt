package local.wearshifter.androidmouse

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.net.LocalSocket
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import android.util.Log
import local.wearshifter.core.*
import java.util.UUID
import java.util.concurrent.Executors
import java.time.Instant

/** RFCOMM 与局域网 TLS 共用有序读写。关闭原始连接即可中断等待或输入。 */
@SuppressLint("MissingPermission")
internal class ClassicTransport(private val context:Context,private val handler:Handler,private val cursor:(AimCursor)->Unit,
    private val connected:()->Unit,private val ack:(Int,Int)->Unit,private val failed:(String)->Unit) {
    private val lock=Any()
    private val journal=context.filesDir.resolve("classic-connection.log")
    private val udpWriter = Executors.newSingleThreadExecutor { r -> Thread(r, "Mouse-WiFi-write").apply { isDaemon = true } }
    private val writer=Executors.newSingleThreadScheduledExecutor{r->Thread(r,"Mouse-RFCOMM-write").apply{isDaemon=true}}
    private var socket:BluetoothSocket?=null
    private var networkSocket: Socket? = null
    private var receiver: ServerSocket? = null
    private var primary: OutputStream? = null
    private var approval: CompletableFuture<Boolean>? = null
    private val local = LocalNetwork(context)

    fun answer(accepted: Boolean) { synchronized(lock) { approval }?.complete(accepted) }

    fun connectNetwork(pc: LanComputer, pair: Boolean, listening: (String)->Unit, verify: (String)->Unit, authorized: (LanComputer)->Unit) {
        close()
        val ticket = synchronized(lock) { epoch }
        Thread({
            var currentSocket: Socket?=null
            try {
                val raw=if (pc.fromPc) ServerSocket().use { server ->
                    synchronized(lock) {
                        if (ticket!=epoch) return@Thread
                        receiver=server
                    }
                    local.accept(server) { address -> handler.post { if (current(ticket)) listening(address) } }
                } else Socket()
                currentSocket=raw
                synchronized(lock) {
                    if (ticket!=epoch) return@Thread
                    receiver=null
                    networkSocket=raw
                }
                val link=local.open(raw,pc,pair) { code ->
                    val reply=CompletableFuture<Boolean>()
                    synchronized(lock) {
                        if (ticket!=epoch) return@open false
                        approval=reply
                    }
                    handler.post { if (current(ticket)) verify(code) }
                    try { reply.get(43,TimeUnit.SECONDS) } finally { synchronized(lock) { if (approval===reply) approval=null } }
                }
                link.use {
                    synchronized(lock) {
                        if (ticket!=epoch) return@Thread
                        primary=it.socket.outputStream
                        online=true
                    }
                    handler.post {
                        if (current(ticket)) { authorized(it.computer); connected() }
                    }
                    readReplies(it.socket.inputStream,ticket)
                }
            } catch (e: Exception) {
                val reason=when {
                    e is LanProblem -> e.message ?: "配对未完成"
                    e is javax.net.ssl.SSLHandshakeException -> "无法验证电脑身份，请核对地址并重新配对"
                    e is java.util.concurrent.TimeoutException -> "配对超时，请重新尝试"
                    e is SecurityException -> "请允许局域网访问后再试"
                    pair && pc.fromPc -> "未连上电脑。请点「由电脑连接」，确认电脑填的是手机当前 IP，且两端在同一局域网"
                    pair -> "配对未完成，请确认电脑已点「开始配对」，或改用「由电脑连接」"
                    else -> "局域网已断开，正在尝试重连"
                }
                handler.post { if (current(ticket)) failed(reason) }
            } finally { runCatching { currentSocket?.close() } }
        },"Mouse-LAN").apply { isDaemon=true; start() }
    }
    private var cable: CableLink? = null
    @Volatile private var wifi: WifiLink? = null
    private var usb: LocalSocket? = null
    private var epoch=0
    private var busy=false
    private var online=false
    @Synchronized fun record(value:String){val text="${Instant.now()} event=rfcomm $value\n";Log.i("AndroidMouse",text.trim());try{if(journal.length()+text.toByteArray().size>65536)journal.writeText(text)else journal.appendText(text)}catch(_:java.io.IOException){}}
    fun connect(device:BluetoothDevice){
        close();val ticket=synchronized(lock){epoch}
        record("connect host=${device.address} paired=${device.bondState==BluetoothDevice.BOND_BONDED}")
        Thread({
            try {
                val peer=device.createRfcommSocketToServiceRecord(UUID.fromString(ClassicWire.SERVICE_UUID))
                synchronized(lock){if(ticket!=epoch){peer.close();return@Thread};socket=peer}
                peer.connect()
                synchronized(lock){if(ticket!=epoch){peer.close();return@Thread};primary=peer.outputStream;online=true}
                handler.post{if(current(ticket)){record("socket-connected");connected()}}
                readReplies(peer.inputStream, ticket)
            }catch(e:Exception){handler.post{if(current(ticket)){record("failed reason=${e.javaClass.simpleName}:${e.message}");failed("专用串口连接失败：${e.message?:e.javaClass.simpleName}")}}}
        },"Mouse-RFCOMM-read").apply{isDaemon=true;start()}
    }
    private fun readReplies(input: InputStream, ticket: Int) {
        val decoder = ClassicDecoder()
        val buffer = ByteArray(1024)
        var metrics:AimMetrics?=null
        while (current(ticket)) {
            val n = input.read(buffer)
            if (n < 0) throw java.io.EOFException("Host closed")
            for (frame in decoder.feed(buffer.copyOf(n))) {
                if (frame.kind==ClassicWire.CURSOR) {
                    val position=AimCursor.decode(frame.payload,metrics)
                    metrics=if (position==null) AimMetrics.decode(frame.payload) else null
                    if (position==null) continue
                    handler.post { if (current(ticket)) cursor(position) }
                    continue
                }
                metrics=null
                require(frame.kind == ClassicWire.ACK)
                val seq = (frame.payload[0].toInt() and 255) or ((frame.payload[1].toInt() and 255) shl 8)
                val status = frame.payload[2].toInt() and 255
                handler.post {
                    if (current(ticket)) {
                        if (status!=AimFrame.DISPLAYS_CHANGED) wifi?.pairedAck(seq)
                        ack(seq, status)
                    }
                }
            }
        }
    }

    // 加速协商固定走已配对的蓝牙，不能被当前数据通道重定向。
    private fun wifiControl(ticket: Int, link: WifiLink?, frame: ClassicFrame) {
        writer.execute {
            val peer = synchronized(lock) { if (ticket == epoch && (link == null || link === wifi)) socket else null }
                ?: return@execute
            try { peer.outputStream.write(frame.encoded()) } catch (_: java.io.IOException) {
                handler.post { if (current(ticket)) failed("蓝牙连接已断开") }
            }
        }
    }

    fun tryWifi(status: (Boolean) -> Unit) {
        val ticket = synchronized(lock) { if (!online || wifi != null || usb != null) return; epoch }
        val copies = WifiCopies(writer) { bytes ->
            val target = synchronized(lock) { if (ticket == epoch) socket else null }
            try { target?.outputStream?.write(bytes) } catch (_: java.io.IOException) { /* 连接关闭由读线程处理 */ }
        }
        val link = try { WifiLink(context, copies) } catch (_: Exception) { status(false); return }
        wifi = link
        Thread({
            try {
                link.listen({ offer ->
                    if (current(ticket) && wifi === link)
                        wifiControl(ticket, link, ClassicFrame(ClassicWire.WIFI, offer))
                }, { lowLatency ->
                    handler.post { if (current(ticket) && wifi === link) {
                        record("wifi-ready lowLatency=$lowLatency")
                        status(true)
                    } }
                }, { sequence, result, rtt ->
                    handler.post { if (current(ticket) && wifi === link) {
                        Log.d("AndroidMouse", "event=wifi-ack rttMs=$rtt")
                        ack(sequence, result)
                    } }
                })
            } catch (e: Exception) {
                handler.post { if (current(ticket) && wifi === link) {
                    val cause = if (e is IllegalStateException) e.message else e.javaClass.simpleName
                    record("wifi-closed reason=$cause")
                    stopWifi()
                    status(false)
                } }
            } finally { link.close() }
        }, "Mouse-WiFi-read").apply { isDaemon = true; start() }
    }

    fun stopWifi() {
        val old = wifi ?: return
        wifi = null
        old.close()
        wifiControl(epoch, null, ClassicFrame(ClassicWire.WIFI_CLOSE, byteArrayOf()))
    }

    // 握手密钥仅经已授权的主通道发出。通道切换共用单写入队列和事件序号。
    fun tryCable(ready: (Boolean) -> Unit) {
        val ticket = synchronized(lock) { if (!online || cable != null) return; epoch }
        val link = try { CableLink() } catch (_: Exception) { ready(false); return }
        cable = link
        val request = ClassicFrame(ClassicWire.CABLE, link.key).encoded()
        writer.execute {
            val peer = synchronized(lock) { if (ticket == epoch) primary else null } ?: return@execute
            try { peer.write(request) } catch (_: java.io.IOException) { link.close() }
        }
        Thread({
            var active = false
            try {
                val peer = link.accept()
                synchronized(lock) {
                    if (ticket != epoch || cable !== link) { link.close(); return@Thread }
                    usb = peer
                    active = true
                }
                handler.post { if (current(ticket)) { record("usb-ready"); ready(true) } }
                readReplies(peer.inputStream, ticket)
            } catch (e: Exception) {
                handler.post {
                    if (current(ticket) && cable === link) {
                        record("usb-closed active=$active reason=${e.javaClass.simpleName}")
                        if (active) failed("USB 已断开，正在恢复蓝牙")
                        else { cable = null; ready(false) }
                    }
                }
            } finally { link.close() }
        }, "Mouse-USB-read").apply { isDaemon = true; start() }
    }

    private fun current(ticket:Int)=synchronized(lock){ticket==epoch}
    fun write(frame:ClassicFrame,done:(Boolean)->Unit):Boolean {
        val peer:OutputStream;val wire:LocalSocket?;val ticket:Int
        synchronized(lock){if(!online||busy)return false;peer=primary?:return false;wire=usb;ticket=epoch;busy=true}
        val radio = wifi?.takeIf { wire == null && it.ready && WifiPackets.allows(frame) }
        (if (radio != null) udpWriter else writer).execute {
            val success = try {
                if (radio != null) radio.write(frame)
                else (wire?.outputStream ?: peer).write(frame.encoded())
                true
            } catch (_: Exception) { false }
            handler.post{if(current(ticket)){synchronized(lock){busy=false};done(success)}}
        }
        return true
    }
    fun close() {
        val old = synchronized(lock) {
            epoch++; online = false; busy = false; usb = null
            runCatching { receiver?.close() }
            receiver=null
            primary=null
            approval?.complete(false)
            approval=null
            Triple(socket,cable,networkSocket).also { socket=null; cable=null; networkSocket=null }
        }
        wifi?.close(); wifi = null
        old.second?.close()
        runCatching { old.third?.close() }
        try { old.first?.close() } catch (_: java.io.IOException) { }
    }
    fun destroy(){close();writer.shutdownNow();udpWriter.shutdownNow()}
}
