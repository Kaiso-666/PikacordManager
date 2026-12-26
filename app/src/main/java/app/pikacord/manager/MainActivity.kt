package app.pikacord.manager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ColorRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var tvStatus: TextView
    private lateinit var btnInstall: Button
    private lateinit var pbProgress: LinearProgressIndicator
    private lateinit var dotStatus: View

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startInstallService() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tv_status)
        btnInstall = findViewById(R.id.btn_install)
        pbProgress = findViewById(R.id.pb_progress)
        dotStatus = findViewById(R.id.dot_status)

        btnInstall.setOnClickListener { startFlow() }

        // State lives in Pipeline + InstallService, so the UI just renders it (also after rotation/return).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Pipeline.state.collect { render(it) }
            }
        }
    }

    private fun startFlow() {
        val state = Pipeline.state.value
        if (state is PipelineState.Running || state is PipelineState.AwaitingConfirm) return
        if (!ApkInstaller.canInstallPackages(this)) {
            tvStatus.text = getString(R.string.status_need_permission)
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
        when (state) {
            PipelineState.Idle -> {
                paintDot(R.color.pikacord_yellow)
                tvStatus.text = getString(R.string.status_idle)
                btnInstall.text = getString(R.string.action_install)
                btnInstall.isEnabled = true
                pbProgress.visibility = View.GONE
            }
            is PipelineState.Running -> {
                paintDot(R.color.pikacord_yellow)
                tvStatus.text = state.stage
                btnInstall.text = getString(R.string.action_working)
                btnInstall.isEnabled = false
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
                tvStatus.text = getString(R.string.status_confirm)
                btnInstall.text = getString(R.string.action_confirm_wait)
                btnInstall.isEnabled = false
                pbProgress.visibility = View.GONE
                if (Pipeline.consumeConfirmForActivity()) {
                    runCatching { startActivity(state.confirmIntent) }
                }
            }
            is PipelineState.Installed -> {
                paintDot(R.color.status_ok)
                tvStatus.text = state.message
                btnInstall.text = getString(R.string.action_reinstall)
                btnInstall.isEnabled = true
                pbProgress.visibility = View.GONE
            }
            is PipelineState.Failed -> {
                paintDot(R.color.status_err)
                tvStatus.text = getString(R.string.status_error, state.message)
                btnInstall.text = getString(R.string.action_install)
                btnInstall.isEnabled = true
                pbProgress.visibility = View.GONE
            }
        }
    }

    private fun paintDot(@ColorRes colorRes: Int) {
        ViewCompat.setBackgroundTintList(dotStatus, ColorStateList.valueOf(ContextCompat.getColor(this, colorRes)))
    }
}
