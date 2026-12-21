package local.wearshifter.androidmouse

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.Closeable
import java.io.DataInputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 仅在已配对的串口会话内协商。随机密钥不落盘，端点名称仅取摘要。 */
internal class CableLink : Closeable {
    val key = ByteArray(32).also(SecureRandom()::nextBytes)
    private val name = "wearshifter." + MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it) }
    private val listener = LocalServerSocket(name)
    @Volatile private var closed = false
    @Volatile private var client: LocalSocket? = null

    private fun proof(side: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(side.toByteArray())
    }

    fun accept(): LocalSocket {
        val poll = StructPollfd().apply {
            fd = listener.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        check(Os.poll(arrayOf(poll), 6500) > 0 && !closed)
        val peer = listener.accept()
        client = peer
        listener.close()
        check(!closed)
        // ADB 转发的连接来自系统 shell 或调试守护进程，拒绝其他本地应用。
        check(peer.peerCredentials.uid in listOf(2000, 0))
        peer.soTimeout = 3000
        peer.outputStream.write(proof("phone"))
        val response = ByteArray(32)
        DataInputStream(peer.inputStream).readFully(response)
        check(MessageDigest.isEqual(response, proof("mac")) && !closed)
        peer.soTimeout = 0
        return peer
    }

    override fun close() {
        closed = true
        runCatching { listener.close() }
        runCatching { client?.close() }
    }
}
