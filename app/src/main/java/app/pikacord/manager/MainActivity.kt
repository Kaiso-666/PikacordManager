package app.pikacord.manager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ColorRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var tvStateTitle: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvVersion: TextView
    private lateinit var btnInstall: MaterialButton
    private lateinit var btnReinstall: MaterialButton
    private lateinit var pbProgress: LinearProgressIndicator
    private lateinit var dotStatus: View
    private lateinit var cardUpdate: MaterialCardView
    private lateinit var tvUpdateTitle: TextView
    private lateinit var tvUpdateBody: TextView
    private lateinit var btnUpdate: MaterialButton
    private lateinit var btnHeaderUpdate: MaterialButton

    private var versionName: String = "?"
    private var primaryAction: () -> Unit = {}
    private var updateInfo: UpdateChecker.Update? = null
    private var updateBusy = false
    private var pipelineBusy = false

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startInstallService() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStateTitle = findViewById(R.id.tv_state_title)
        tvStatus = findViewById(R.id.tv_status)
        tvVersion = findViewById(R.id.tv_version)
        btnInstall = findViewById(R.id.btn_install)
        btnReinstall = findViewById(R.id.btn_reinstall)
        pbProgress = findViewById(R.id.pb_progress)
        dotStatus = findViewById(R.id.dot_status)
        cardUpdate = findViewById(R.id.card_update)
        tvUpdateTitle = findViewById(R.id.tv_update_title)
        tvUpdateBody = findViewById(R.id.tv_update_body)
        btnUpdate = findViewById(R.id.btn_update)
        btnHeaderUpdate = findViewById(R.id.btn_header_update)

        versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "?"
        tvVersion.text = getString(R.string.header_version, versionName)

        btnInstall.setOnClickListener { primaryAction() }
        btnReinstall.setOnClickListener { startFlow() }
        btnUpdate.setOnClickListener { startUpdate() }
        btnHeaderUpdate.setOnClickListener { startUpdate() }
        findViewById<MaterialCardView>(R.id.card_source).setOnClickListener { openSource() }

        // State lives in Pipeline + InstallService, so the UI just renders it (also after rotation/return).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Pipeline.state.collect { render(it) }
            }
        }

        // Quiet background check: only surfaces a card when a newer manager exists.
        lifecycleScope.launch {
            when (val result = UpdateChecker.check(versionName)) {
                is UpdateChecker.CheckResult.UpdateVal -> showUpdate(result.update)
                is UpdateChecker.CheckResult.NoUpdate -> { /* silently up-to-date */ }
                is UpdateChecker.CheckResult.Error -> {
                    // Quiet background check: stay silent on network/parse errors.
                    android.util.Log.w("PikacordManager", "Update check failed: ${result.message}")
                }
            }
        }
    }

    private fun showUpdate(update: UpdateChecker.Update) {
        updateInfo = update
        tvUpdateTitle.text = getString(R.string.update_title, update.version)
        tvUpdateBody.text = getString(R.string.update_body, versionName)
        cardUpdate.visibility = View.VISIBLE
        btnHeaderUpdate.visibility = View.VISIBLE
        btnUpdate.isEnabled = !updateBusy
        btnHeaderUpdate.isEnabled = !updateBusy && !pipelineBusy
    }

    private fun startUpdate() {
        if (updateBusy || updateInfo == null) return
        if (!ApkInstaller.canInstallPackages(this)) {
            tvUpdateBody.text = getString(R.string.status_need_permission)
            ApkInstaller.openInstallPermissionSettings(this)
            return
        }
        updateBusy = true
        btnUpdate.isEnabled = false
        btnHeaderUpdate.isEnabled = false
        tvUpdateBody.text = getString(R.string.update_downloading)
        lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    val dest = File(cacheDir, "pikacord-manager-update.apk")
                    if (dest.exists()) dest.delete()
                    Downloader.download(UpdateChecker.APK_URL, dest)
                    dest
                }
                tvUpdateBody.text = getString(R.string.update_installing)
                ApkInstaller.resultListener = ::onUpdateInstallEvent
                ApkInstaller.install(this@MainActivity, listOf(apk))
            } catch (e: Exception) {
                updateBusy = false
                ApkInstaller.resultListener = null
                btnUpdate.isEnabled = true
                btnHeaderUpdate.isEnabled = !pipelineBusy
                tvUpdateBody.text = getString(R.string.update_failed, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun onUpdateInstallEvent(event: InstallEvent) {
        when (event) {
            is InstallEvent.NeedConfirm -> runCatching { startActivity(event.intent) }
            InstallEvent.Success -> {
                updateBusy = false
                ApkInstaller.resultListener = null
                tvUpdateBody.text = getString(R.string.update_done)
                btnUpdate.visibility = View.GONE
                btnHeaderUpdate.visibility = View.GONE
            }
            is InstallEvent.Failure -> {
                updateBusy = false
                btnUpdate.isEnabled = true
                btnHeaderUpdate.isEnabled = !pipelineBusy
                tvUpdateBody.text = getString(R.string.update_failed, event.message)
            }
        }
    }

    private fun openSource() {
        val url = UpdateChecker.REPO_URL
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, url, Toast.LENGTH_LONG).show() }
    }

    private fun openPikacord() {
        val intent = packageManager.getLaunchIntentForPackage(INSTALLED_PACKAGE)
        if (intent == null) {
            Pipeline.set(PipelineState.Failed(getString(R.string.open_failed)))
            return
        }
        runCatching { startActivity(intent) }
            .onFailure { Pipeline.set(PipelineState.Failed(getString(R.string.open_failed))) }
    }

    private fun startFlow() {
        val state = Pipeline.state.value
        if (state is PipelineState.Running || state is PipelineState.AwaitingConfirm) return
        if (!ApkInstaller.canInstallPackages(this)) {
            Pipeline.set(PipelineState.Failed(getString(R.string.status_need_permission)))
            ApkInstaller.openInstallPermissionSettings(this)
            return
        }
        // Ask once on Android 13+ so progress is visible in the notification shade; the work runs either way.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startInstallService()
    }

    private fun startInstallService() {
        val state = Pipeline.state.value
        if (state is PipelineState.Running || state is PipelineState.AwaitingConfirm) return
        Pipeline.set(PipelineState.Running(getString(R.string.status_starting), null))
        ContextCompat.startForegroundService(
            this,
            Intent(this, InstallService::class.java).setAction(InstallService.ACTION_RUN)
        )
    }

    private fun render(state: PipelineState) {
        pipelineBusy = state is PipelineState.Running || state is PipelineState.AwaitingConfirm
        btnHeaderUpdate.isEnabled = !pipelineBusy && !updateBusy
        if (updateInfo != null && !updateBusy) btnUpdate.isEnabled = !pipelineBusy

        when (state) {
            PipelineState.Idle -> {
                paintDot(R.color.pikacord_yellow)
                tvStateTitle.text = getString(R.string.state_idle_title)
                tvStatus.text = getString(R.string.status_idle)
                primaryAction = { startFlow() }
                btnInstall.text = getString(R.string.action_install)
                btnInstall.isEnabled = true
                btnReinstall.visibility = View.GONE
                pbProgress.visibility = View.GONE
            }
            is PipelineState.Running -> {
                paintDot(R.color.pikacord_yellow)
                tvStateTitle.text = getString(R.string.state_running_title)
                tvStatus.text = state.stage
                primaryAction = {}
                btnInstall.text = getString(R.string.action_working)
                btnInstall.isEnabled = false
                btnReinstall.visibility = View.GONE
                pbProgress.visibility = View.VISIBLE
                val pct = state.progress
                if (pct == null) {
                    pbProgress.isIndeterminate = true
                } else {
                    pbProgress.isIndeterminate = false
                    pbProgress.setProgressCompat(pct.coerceIn(0, 100), true)
                }
            }
            is PipelineState.AwaitingConfirm -> {
                paintDot(R.color.pikacord_yellow)
                tvStateTitle.text = getString(R.string.state_confirm_title)
                tvStatus.text = getString(R.string.status_confirm)
                primaryAction = {}
                btnInstall.text = getString(R.string.action_confirm_wait)
                btnInstall.isEnabled = false
                btnReinstall.visibility = View.GONE
                pbProgress.visibility = View.GONE
                if (Pipeline.consumeConfirmForActivity()) {
                    runCatching { startActivity(state.confirmIntent) }
                }
            }
            is PipelineState.Installed -> {
                paintDot(R.color.status_ok)
                tvStateTitle.text = getString(R.string.state_installed_title)
                tvStatus.text = getString(R.string.status_installed)
                primaryAction = { openPikacord() }
                btnInstall.text = getString(R.string.action_open)
                btnInstall.isEnabled = true
                btnReinstall.visibility = View.VISIBLE
                pbProgress.visibility = View.GONE
            }
            is PipelineState.Failed -> {
                paintDot(R.color.status_err)
                tvStateTitle.text = getString(R.string.state_failed_title)
                tvStatus.text = state.message
                primaryAction = { startFlow() }
                btnInstall.text = getString(R.string.action_try_again)
                btnInstall.isEnabled = true
                btnReinstall.visibility = View.GONE
                pbProgress.visibility = View.GONE
            }
        }
    }

    private fun paintDot(@ColorRes colorRes: Int) {
        ViewCompat.setBackgroundTintList(dotStatus, ColorStateList.valueOf(ContextCompat.getColor(this, colorRes)))
    }

    companion object {
        private const val INSTALLED_PACKAGE = "com.discord"
    }
}
