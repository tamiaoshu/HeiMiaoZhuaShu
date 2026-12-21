package local.wearshifter.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 仅接受内置型号和长度。下载中断或选错文件时保留原来的可用模型。 */
class VerifiedModel(private val file: File, val bytes: Long, private val checksum: String) {
    private val digest = checksum.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    fun valid(): Boolean = file.isFile && file.length() == bytes && file.inputStream().use {
        runCatching { verify(it, null) }.isSuccess
    }

    @Synchronized
    fun install(source: InputStream, progress: (Int) -> Unit = {}) {
        val temp = File.createTempFile("speech-", ".part", file.parentFile)
        try {
            temp.outputStream().use { output ->
                verify(source, output, progress)
                output.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    private fun verify(input: InputStream, output: java.io.OutputStream?, progress: (Int) -> Unit = {}) {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        var total = 0L
        var percent = -1
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > bytes) throw IOException("语音模型大小不符")
            hash.update(buffer, 0, n)
            output?.write(buffer, 0, n)
            val current = (100 * total / bytes).toInt()
            if (percent != current) { percent = current; progress(current) }
        }
        if (total != bytes || !hash.digest().contentEquals(digest)) throw IOException("语音模型校验未通过")
    }
}
