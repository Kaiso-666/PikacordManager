package app.pikacord.manager

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

/** Checks GitHub Releases for a newer Pikacord Manager; never throws into the UI. */
object UpdateChecker {
    private const val LATEST_API =
        "https://api.github.com/repos/Kaiso-666/PikacordManager/releases/latest"
    const val APK_URL =
        "https://github.com/Kaiso-666/PikacordManager/releases/latest/download/pikacord-manager.apk"
    const val RELEASES_URL = "https://github.com/Kaiso-666/PikacordManager/releases/latest"
    const val REPO_URL = "https://github.com/Kaiso-666/PikacordManager"

    data class Update(val version: String, val releaseUrl: String)

    /** Result of an update check: distinguishes "no update" from "error". */
    sealed class CheckResult {
        /** No update available (user is up to date). */
        object NoUpdate : CheckResult()
        /** An update is available. */
        data class UpdateVal(val update: Update) : CheckResult()
        /** An error occurred during the check. */
        data class Error(val message: String) : CheckResult()
    }

    suspend fun check(currentVersion: String): CheckResult = withContext(Dispatchers.IO) {
        try {
            val conn = (URI(LATEST_API).toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "PikacordManager/$currentVersion")
            }
            try {
                val responseCode = conn.responseCode
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val json = JSONObject(body)
                    val tag = json.optString("tag_name").trim().removePrefix("v").removePrefix("V")
                    if (tag.isEmpty() || !isNewer(tag, currentVersion)) {
                        return@withContext CheckResult.NoUpdate
                    }
                    val releaseUrl = json.optString("html_url").ifBlank { RELEASES_URL }
                    return@withContext CheckResult.UpdateVal(Update(tag, releaseUrl))
                } else if (responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                    return@withContext CheckResult.NoUpdate
                } else if (responseCode == 429) {
                    return@withContext CheckResult.Error("Update check rate limited. Please try again later.")
                } else {
                    return@withContext CheckResult.Error(
                        "Update check failed (HTTP ${responseCode})"
                    )
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            val msg = if (e is org.json.JSONException) {
                "Failed to parse update information"
            } else {
                "${e.message ?: "Unknown error"}"
            }
            CheckResult.Error(msg)
        }
    }

    /** Numeric dotted comparison ("0.2.0" > "0.1.10"); non-numeric segments are ignored. */
    fun isNewer(remote: String, current: String): Boolean {
        val r = parts(remote)
        val c = parts(current)
        val n = maxOf(r.size, c.size)
        for (i in 0 until n) {
            val a = r.getOrElse(i) { 0 }
            val b = c.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun parts(v: String): List<Int> =
        v.substringBefore('-').substringBefore('+').split('.')
            .map { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
}
