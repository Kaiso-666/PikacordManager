package app.pikacord.manager

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var tvStatus: TextView
    private lateinit var btnInstall: Button
    private lateinit var pbProgress: ProgressBar
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tv_status)
        btnInstall = findViewById(R.id.btn_install)
        pbProgress = findViewById(R.id.pb_progress)

        btnInstall.setOnClickListener { startInstallFlow() }
    }

    private fun startInstallFlow() {
        if (busy) return
        busy = true
        btnInstall.isEnabled = false
        pbProgress.visibility = View.VISIBLE
        pbProgress.progress = 0

        lifecycleScope.launch {
            try {
                setStatus(getString(R.string.status_fetching))
                val manifest = ManifestClient.fetch()
                val discord = manifest.discord

                val dest = File(cacheDir, "discord-${discord.version}.apk")
                val cachedValid = dest.exists() && discord.sha256.isNotEmpty() &&
                    Downloader.sha256(dest).equals(discord.sha256, ignoreCase = true)

                if (!cachedValid) {
                    dest.delete()
                    Downloader.download(discord.url, dest) { downloaded, contentLength ->
                        val size = if (contentLength > 0) contentLength else discord.size
                        val pct = if (size > 0) ((downloaded * 100) / size).toInt().coerceIn(0, 100) else 0
                        runOnUiThread {
                            pbProgress.progress = pct
                            tvStatus.text = getString(R.string.status_downloading, discord.version, pct)
                        }
                    }
                }
                pbProgress.progress = 100

                setStatus(getString(R.string.status_verifying))
                val actual = Downloader.sha256(dest)
                if (discord.sha256.isNotEmpty() && !actual.equals(discord.sha256, ignoreCase = true)) {
                    dest.delete()
                    throw IllegalStateException("SHA-256 mismatch for Discord APK (got $actual)")
                }

                setStatus(getString(R.string.status_patching))
                val out = File(cacheDir, "pikacord-patched.apk")
                StubPatcher().patch(dest, out, manifest)

                ApkInstaller.install(this@MainActivity, out)
                setStatus(getString(R.string.status_done))
            } catch (e: PatcherNotImplementedException) {
                setStatus(getString(R.string.status_patcher_missing))
            } catch (e: Exception) {
                setStatus(getString(R.string.status_error, e.message ?: e.javaClass.simpleName))
            } finally {
                busy = false
                btnInstall.isEnabled = true
                pbProgress.visibility = View.GONE
            }
        }
    }

    private fun setStatus(text: String) {
        tvStatus.text = text
    }
}
