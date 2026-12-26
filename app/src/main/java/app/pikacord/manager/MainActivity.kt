package app.pikacord.manager

import android.app.AlertDialog
import android.content.Intent
import android.os.AsyncTask
import android.os.Bundle
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    enum class State { Idle, Fetching, Downloading, Downloaded, Error }

    private var state: State = State.Idle
    private var manifest: PikacordManifest? = null

    // UI fields (simplified: just the Kotlin logic; XML layout handles views)
    private lateinit var tvVersion: TextView
    private lateinit var tvTarget: TextView
    private lateinit var pbProgress: ProgressBar
    private lateinit var btnCheck: android.widget.Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvVersion = findViewById(R.id.tv_version)
        tvTarget = findViewById(R.id.tv_target)
        pbProgress = findViewById(R.id.pb_progress)
        btnCheck = findViewById(R.id.btn_check)

        btnCheck.setOnClickListener { checkAndDownload() }
        updateUI(State.Idle)
    }

    private fun checkAndDownload() {
        withContext(Dispatchers.Default) {
            try {
                state = State.Fetching
                uiThread { updateUI(State.Fetching) }
                manifest = ManifestClient.fetchManifest()
                uiThread { updateUI(State.Downloaded) }
            } catch (e: Exception) {
                uiThread { showError(e.message ?: "Unknown error") }
                uiThread { updateUI(State.Idle) }
            }
        }
    }

    private fun startDownload() {
        if (manifest == null) return
        withContext(Dispatchers.IO) {
            try {
                val dest = cacheDir.resolve("discord.apk").file
                pbProgress.visibility = android.view.View.VISIBLE
                Downloader.downloadFile(
                    manifest!!.bundle.url,
                    dest,
                    progress = { pbProgress.progress = it }
                )
                if (Downloader.verifySha256(dest, manifest!!.bundle.sha256)) {
                    // Patch stub — milestone 2 will replace this
                    val out = File(cacheDir, "pikacord.apk")
                    StubPatcher().patch(dest, out, manifest!!)
                    // Install the (unpatched) APK
                    ApkInstaller.installApk(this, out)
                    uiThread { updateUI(State.Downloaded) }
                } else {
                    showError("SHA-256 mismatch")
                    uiThread { updateUI(State.Idle) }
                }
            } catch (e: Exception) {
                uiThread { showError(e.message ?: "Download failed") }
                uiThread { updateUI(State.Idle) }
            }
        }
    }

    private fun showError(msg: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.title_error)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok) { _, _ -> updateUI(State.Idle) }
            .show()
    }

    private fun updateUI(s: State) {
        runOnUiThread {
            when (s) {
                State.Idle -> {
                    pbProgress.visibility = android.view.View.GONE
                    btnCheck.text = getString(R.string.title_check)
                    tvVersion.text = ""
                    tvTarget.text = ""
                    state = State.Idle
                }
                State.Fetching -> {
                    btnCheck.text = "Fetching manifest..."
                    state = State.Fetching
                }
                State.Downloading -> {
                    btnCheck.text = "Downloading..."
                }
                State.Downloaded -> {
                    btnCheck.text = "Patching engine coming in next milestone"
                    tvVersion.text = "Discord ${manifest!!.discord.version}"
                    tvTarget.text = "Pinned bundle: ${manifest!!.bundle.url}"
                    state = State.Downloaded
                }
            }
        }
    }

    private fun uiThread(block: Runnable) {
        runOnUiThread(block)
    }
}