package app.pikacord.manager

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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

        btnInstall.setOnClickListener { startFlow() }
    }

    private fun startFlow() {
        if (busy) return
        if (!ApkInstaller.canInstallPackages(this)) {
            setStatus(getString(R.string.status_need_permission))
            ApkInstaller.openInstallPermissionSettings(this)
            return
        }

        busy = true
        btnInstall.isEnabled = false
        pbProgress.progress = 0
        pbProgress.visibility = View.VISIBLE

        ApkInstaller.resultListener = { ok, msg ->
            runOnUiThread {
                if (ok) setStatus(getString(R.string.status_installed))
                else setStatus(getString(R.string.status_error, msg))
            }
        }

        lifecycleScope.launch {
            try {
                setStatus(getString(R.string.status_fetching))
                val manifest = ManifestClient.fetch()
                setStatus(getString(R.string.status_manifest, manifest.discord.version, manifest.discord.parts.size))

                val workDir = File(cacheDir, "pikacord-${manifest.discord.versionCode}")
                val outcome = ApkPatcher(this@MainActivity).prepare(
                    manifest = manifest,
                    workDir = workDir,
                    onStage = { stage -> runOnUiThread { tvStatus.text = stage } },
                    onProgress = { pct -> runOnUiThread { pbProgress.progress = pct } },
                )

                setStatus(getString(R.string.status_installing))
                ApkInstaller.install(this@MainActivity, outcome.apks)
                setStatus(getString(R.string.status_confirm))
            } catch (e: CancellationException) {
                throw e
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
