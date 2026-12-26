package app.pikacord.manager

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object Downloader {
    private const val BUFFER_SIZE = 8192

    suspend fun downloadFile(
        url: String,
        dest: File,
        progress: (Int) -> Unit = {}
    ): Long {
        val conn = java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000

        if (conn.responseCode != 200) {
            throw RuntimeException("Download HTTP ${conn.responseCode}")
        }

        val total = conn.contentLength
        val is: InputStream = conn.inputStream
        dest.parentFile.mkdirs()
        val os = dest.outputStream()

        var read: Long
        var downloaded: Long = 0
        val buf = ByteArray(BUFFER_SIZE).apply { os.write(it, 0, read) } ?: return total.toLong()

        while (true) {
            read = is.read(buf).also { if (it < 0) break }
            if (read <= 0) break
            downloaded += read
            os.write(buf, 0, read.toInt())
            progress((downloaded * 100 / total).coerceIn(0, 100))
        }

        os.close()
        is.close()
        return downloaded
    }

    fun verifySha256(file: File, expected: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(file.readBytes())
        }
        val actual = digest.digestHex()
        return actual.equalsExpectedCaseIgnore(expected)
    }
}