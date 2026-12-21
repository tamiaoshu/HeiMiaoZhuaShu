package local.wearshifter.core

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.net.ServerSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

data class LanComputer(val address: String, val name: String, val fingerprint: String?, val fromPc: Boolean = false)
data class LanConnection(val socket: SSLSocket, val computer: LanComputer) : Closeable {
    override fun close() = socket.close()
}
class LanProblem(message: String) : IOException(message)

/** 安卓与 Windows 使用同一组 TLS 和配对消息，局域网发现结果只作为候选。 */
object LanClient {
    const val PORT = 54365
    private val random = SecureRandom()
    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
    private fun pin(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    fun request(): ByteArray = "LX-FIND1".toByteArray() + ByteArray(16).also(random::nextBytes)
    fun parseReply(request: ByteArray, response: ByteArray, address: String): LanComputer? {
        if (request.size != 24 || response.size !in 57..152 ||
            !response.copyOfRange(0,8).contentEquals("LX-HOST1".toByteArray()) ||
            !response.copyOfRange(8,24).contentEquals(request.copyOfRange(8,24))) return null
        val name = String(response,56,response.size-56,Charsets.UTF_8)
            .filter { it.isLetterOrDigit() || it in "-_. " }.trim().take(48)
        return LanComputer(address,name.ifEmpty { "Windows" },pin(response.copyOfRange(24,56)))
    }

    fun privateAddress(text: String): ByteArray? {
        val fields = text.trim().split('.')
        if (fields.size!=4) return null
        val bytes = ByteArray(4)
        fields.forEachIndexed { i, field ->
            if (field.length !in 1..3 || field.any { it !in '0'..'9' }) return null
            bytes[i] = (field.toIntOrNull()?.takeIf { it in 0..255 } ?: return null).toByte()
        }
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        return bytes.takeIf { a==10 || a==172 && b in 16..31 || a==192 && b==168 }
    }

    fun sameLan(local: ByteArray, prefix: Int, remote: ByteArray): Boolean {
        if (local.size!=4 || remote.size!=4 || prefix !in 1..30) return false
        val mask = -1 shl (32-prefix)
        val here = ByteBuffer.wrap(local).int
        val there = ByteBuffer.wrap(remote).int
        val host = there and mask.inv()
        return here!=there && (here and mask)==(there and mask) && host!=0 && host!=mask.inv()
    }

    /** 电脑主动连接时，手机只在前台等待本机 Wi-Fi 子网里的一个连接。 */
    fun acceptLocal(listener: ServerSocket, local: Inet4Address, prefix: Int, ready: (String)->Unit): Socket {
        check(local.isSiteLocalAddress && prefix in 1..30)
        listener.reuseAddress=true
        listener.bind(InetSocketAddress(local,PORT),2)
        ready(requireNotNull(local.hostAddress))
        val end=System.nanoTime()+90_000_000_000L
        while (true) {
            val remaining=(end-System.nanoTime())/1_000_000L
            if (remaining<=0) throw LanProblem("等待电脑超时")
            listener.soTimeout=remaining.toInt()
            val socket=listener.accept()
            if (socket.inetAddress.isSiteLocalAddress && sameLan(local.address,prefix,socket.inetAddress.address)) return socket
            socket.close()
        }
    }

    // 首次确认码绑定这张自签名证书和手机密钥。重连时必须与上次确认的证书完全一致。
    private class ReceiverTrust(private val expected: String?) : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("仅用于验证电脑")
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val cert = chain.singleOrNull() ?: throw CertificateException("需要接收器证书")
            cert.checkValidity()
            if (cert.basicConstraints >= 0 || cert.publicKey.algorithm != "RSA" || cert.subjectX500Principal != cert.issuerX500Principal)
                throw CertificateException("接收器证书不匹配")
            cert.verify(cert.publicKey)
            if (expected != null && pin(sha256(cert.encoded)) != expected) throw CertificateException("电脑身份已变化")
        }
    }

    /** 调用方必须将原始 socket 绑定到用户所用 Wi-Fi，并在取消时关闭它。 */
    fun authenticate(raw: Socket, pc: LanComputer, phone: KeyPair, pair: Boolean, approve: (String)->Boolean): LanConnection {
        if (!pair && pc.fingerprint.isNullOrBlank()) throw LanProblem("请先配对电脑")
        raw.tcpNoDelay = true
        raw.soTimeout = 6500
        val context = SSLContext.getInstance("TLS")
        context.init(null,arrayOf(ReceiverTrust(pc.fingerprint)),random)
        val tls = context.socketFactory.createSocket(raw,pc.address,PORT,true) as SSLSocket
        try {
            tls.enabledProtocols = tls.supportedProtocols.filter { it=="TLSv1.3" || it=="TLSv1.2" }.toTypedArray()
            tls.startHandshake()
            val fingerprint = sha256(tls.session.peerCertificates.single().encoded)
            if (pc.fingerprint!=null && pin(fingerprint)!=pc.fingerprint) throw LanProblem("电脑身份已变化，请重新配对")
            val publicKey = phone.public.encoded
            check(publicKey.size==91)
            val nonce = ByteArray(32).also(random::nextBytes)
            val mode: Byte = if (pair) 1 else 2
            val commitment = "WearShifter-LAN-v1".toByteArray() + mode + fingerprint + publicKey + nonce
            val writer = DataOutputStream(tls.outputStream)
            val reader = DataInputStream(tls.inputStream)
            writer.write("LXW1".toByteArray() + mode + publicKey + sha256(commitment))
            writer.flush()
            if (reader.readUnsignedByte()!=1)
                throw LanProblem(when {
                    !pair -> "电脑已取消授权，请忘记电脑后重新配对"
                    pc.fromPc -> "电脑已有配对记录，请在电脑取消授权后重新输入手机 IP"
                    else -> "请先在电脑上点「开始配对」"
                })
            val challenge = ByteArray(32).also(reader::readFully)
            val session = commitment + challenge
            val proof = Signature.getInstance("SHA256withECDSA").run {
                initSign(phone.private)
                update(session)
                sign()
            }
            writer.write(nonce + proof.size.toByte() + proof)
            writer.flush()
            if (pair) {
                if (reader.readUnsignedByte()!=2) throw LanProblem("配对请求未通过")
                val value = (ByteBuffer.wrap(sha256(session)).int.toLong() and 0xffffffffL) % 1_000_000L
                tls.soTimeout = 46000
                if (!approve(String.format(Locale.ROOT,"%06d",value))) throw LanProblem("已取消配对")
                writer.writeByte(3)
                writer.flush()
            }
            if (reader.readUnsignedByte()!=3) throw LanProblem("电脑未授权，请重新配对")
            tls.soTimeout = 0
            return LanConnection(tls,pc.copy(fingerprint=pin(fingerprint)))
        } catch (e: Exception) {
            runCatching { tls.close() }
            throw e
        }
    }
}
