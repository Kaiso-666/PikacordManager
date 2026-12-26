package app.pikacord.manager

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

object ManifestClient {
    const val MANIFEST_URL =
        "https://raw.githubusercontent.com/Kaiso-666/Pikacord/builds/pikacord-manifest.json"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000

    suspend fun fetch(url: String = MANIFEST_URL): PikacordManifest = withContext(Dispatchers.IO) {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("manifest HTTP $code")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            PikacordManifest.parse(body)
        } finally {
            conn.disconnect()
        }
    }
}
