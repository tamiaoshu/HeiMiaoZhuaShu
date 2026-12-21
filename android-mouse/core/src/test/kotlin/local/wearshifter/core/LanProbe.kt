package local.wearshifter.core

import java.io.DataInputStream
import java.net.InetAddress
import java.net.Socket
import java.net.DatagramSocket
import java.net.DatagramPacket
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

/** 由 Windows 接收端的测试程序启动。配对码通过测试管道核对，不接触真实输入窗口。 */
object LanProbe {
    private fun keys() = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    @JvmStatic fun main(args: Array<String>) {
        val phone = keys()
        val artifacts = args.getOrNull(1)?.let(::File)
        val address = if (artifacts==null) "127.0.0.1" else args[0]
        val pc = LanComputer(address,"test",null)
        val port = if (artifacts==null) args.single().toInt() else LanClient.PORT
        fun connect(endpoint: LanComputer, pairing: Boolean, key: KeyPair=phone, allow: Boolean=true): LanConnection {
            val raw = if (args.getOrNull(2)=="accept") java.net.ServerSocket().use { listener ->
                LanClient.acceptLocal(listener,InetAddress.getByName(args[3]) as java.net.Inet4Address,24) { println("listening") }
            } else Socket().apply { connect(java.net.InetSocketAddress(InetAddress.getByName(address),port),3200) }
            return LanClient.authenticate(raw,endpoint,key,pairing) { code ->
                if (!allow) false else if (artifacts!=null) {
                    File(artifacts,"compare.tmp").writeText(code)
                    check(File(artifacts,"compare.tmp").renameTo(File(artifacts,"compare.test")))
                    true
                } else {
                    println(code)
                    readln()=="match"
                }
            }
        }
        fun exchange(link: LanConnection) {
            val socket = link.socket
            socket.soTimeout=4000
            val input = DataInputStream(socket.inputStream)
            var next = ClassicWire.WIFI_HELLO_SEQUENCE
            fun ack(seq: Int, value: Int) {
                val actual = ByteArray(6).also(input::readFully)
                val expected = ClassicFrame(3, byteArrayOf(seq.toByte(),(seq shr 8).toByte(),value.toByte())).encoded()
                check(actual.contentEquals(expected))
            }
            fun send(message: EventMessage) {
                val event = EventPacket(next++,55,message)
                socket.outputStream.write(ClassicFrame(2,event.encoded()).encoded())
                if (message==EventMessage.Control(ControlCommand.HELLO)) { ack(0x5757,0x57); ack(event.sequence,0x41) }
                else if (event.requiresResponse) ack(event.sequence,0)
            }
            send(EventMessage.Control(ControlCommand.HELLO))
            send(EventMessage.Control(ControlCommand.RESUME))
            send(EventMessage.Button(PointerButton.LEFT,ButtonPhase.DOWN))
            send(EventMessage.Button(PointerButton.LEFT,ButtonPhase.UP))
            send(EventMessage.Control(ControlCommand.PAUSE))
            val sync = VoiceSync(ClassicWire.MAX_LENGTH - 1)
            fun drain(): List<Int> = buildList {
                while (true) {
                    val frame = sync.next() ?: break
                    sync.submitted(frame)
                    send(frame)
                    sync.acknowledge(frame)
                    add(frame.op)
                }
            }
            check(drain() == listOf(VoiceWire.START))
            sync.update("识别中的半句话", defer = true)
            check(drain().isEmpty())
            sync.update("手机直连台式机".repeat(4), defer = true)
            sync.confirmWhenDrained()
            check(drain().last() == VoiceWire.SEAL)
            sync.finishWhenDrained(send = true)
            check(drain() == listOf(VoiceWire.SEND))
            send(EventMessage.Control(ControlCommand.DISCONNECT))
        }
        if (artifacts!=null) {
            val target = InetAddress.getByName(address)
            val discovered = if (args.getOrNull(2)=="accept") pc else DatagramSocket().use { udp ->
                udp.soTimeout=1600
                udp.broadcast=true
                val query=LanClient.request()
                val destination=args.getOrNull(2)?.let { InetAddress.getByName(it) } ?: target
                udp.send(DatagramPacket(query,query.size,destination,port))
                val reply=DatagramPacket(ByteArray(200),200)
                runCatching {
                    udp.receive(reply)
                    check(reply.address==target && reply.port==port)
                    LanClient.parseReply(query,reply.data.copyOf(reply.length),address)
                }.getOrNull()
            }
            if (args.getOrNull(2)!="accept") println("discovery="+(discovered!=null))
            val saved=connect(discovered ?: pc,true).use { exchange(it); it.computer }
            connect(saved,false).use { exchange(it) }
            println("pair, click, text and reconnect passed")
            return
        }
        val approved = connect(pc,true).use { exchange(it); it.computer }
        connect(approved,false).use { exchange(it) }
        check(runCatching { connect(approved,false,keys()).close() }.isFailure)
        check(runCatching { connect(approved.copy(fingerprint="wrong"),false).close() }.isFailure)
        check(runCatching { connect(pc,true,allow=false).close() }.isFailure)
        check(runCatching { connect(pc,true).close() }.isFailure)
        println("done")
    }
}
