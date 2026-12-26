package app.pikacord.manager

import java.io.InputStream
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object ManifestClient {
    private const val MANIFEST_URL = "https://raw.githubusercontent.com/Kaiso-666/Pikacord/builds/pikacord-manifest.json"
    private const val CONNECT_TIMEOUT = 10_000
    private const val READ_TIMEOUT = 15_000

    suspend fun fetchManifest(): PikacordManifest {
        val url = java.net.URI(MANIFEST_URL).toURL()
        val conn = url.openConnection() as HttpURLConnection
        conn.setConnectTimeout(CONNECT_TIMEOUT)
        conn.setReadTimeout(READ_TIMEOUT)

        if (conn.responseCode != 200) {
            throw RuntimeException("Manifest HTTP ${conn.responseCode}")
        }

        val is: InputStream = conn.inputStream
        try {
            val data = java.lang.String(is.readBytes(), "UTF-8")
            return PikacordManifest.parse(data)
        } finally {
            is.close()
        }
    }

    private fun MessageDigest.digestHex(): String {
        return this.digest().joinToString("") { "%02x".format(it) }
    }
}