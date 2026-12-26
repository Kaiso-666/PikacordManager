package app.pikacord.manager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the whole download -> verify -> patch -> sign -> install pipeline in a foreground service,
 * so the work keeps going when the activity is backgrounded or destroyed, the screen turns off,
 * and Android does not freeze the app as a cached process. Progress lives in [Pipeline] and in
 * the ongoing notification; the activity only renders state.
 */
class InstallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastProgressBucket = Int.MIN_VALUE

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_RUN) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_NOT_STICKY

        startForegroundCompat(buildNotification(getString(R.string.status_starting), null, true, null))
        acquireWakeLock()
        ApkInstaller.resultListener = ::onInstallEvent
        job = scope.launch { runPipeline() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        ApkInstaller.resultListener = null
        releaseWakeLock()
        super.onDestroy()
    }

    private suspend fun runPipeline() {
        try {
            setStage(getString(R.string.status_fetching))
            val manifest = ManifestClient.fetch()
            setStage(getString(R.string.status_manifest, manifest.discord.version, manifest.discord.parts.size))

            if (manifest.keepPackage) {
                // Same package as stock Discord: save its APKs, then ask for the uninstall so the
                // re-signed build can take its place. Next Install uses the saved copy. If the
                // installed com.discord is already a Pikacord build (signed by us), just update it.
                val installed = InstalledDiscord.fromPackage(this)?.takeIf { !it.patched }
                if (installed != null) {
                    setStage(getString(R.string.status_saving_discord))
                    val saved = withContext(Dispatchers.IO) { InstalledDiscord.snapshot(this@InstallService, installed) }
                    if (!saved) throw IllegalStateException(getString(R.string.status_snapshot_failed))
                    throw IllegalStateException(getString(R.string.status_uninstall_discord))
                }
            }

            // Fresh work dir per run: stale downloads/patched APKs from earlier attempts could be
            // hundreds of MB and the installed-Discord path no longer needs them at all.
            cacheDir.listFiles { f -> f.name.startsWith("pikacord-") }?.forEach { it.deleteRecursively() }
            val workDir = File(cacheDir, "pikacord-${manifest.discord.versionCode}")
            workDir.mkdirs()

            val outcome = ApkPatcher(this).prepare(
                manifest = manifest,
                workDir = workDir,
                onStage = { stage -> setStage(stage) },
                onProgress = { pct -> setProgress(pct) },
            )

            setStage(getString(R.string.status_installing))
            ApkInstaller.install(this, outcome.apks)
            // The session result arrives through InstallResultReceiver -> onInstallEvent().
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            // Localized messages thrown by our own checks are already user-facing; add context
            // only for technical verification/storage failures.
            val m = e.message ?: "Installation failed"
            val msg = when {
                m.contains("verification failed", ignoreCase = true) || m.contains("SHA-256", ignoreCase = true) ->
                    "Downloaded files failed verification. Check your connection and try again.\n$m"
                m.contains("no space", ignoreCase = true) || m.contains("ENOSPC", ignoreCase = true) ->
                    "Not enough storage space. Free up some space and try again."
                else -> m
            }
            fail(msg)
        } catch (e: Exception) {
            fail(e.message ?: e.javaClass.simpleName)
        } finally {
            // Clean up temp work dirs from this run, even on failure (APKs are already copied
            // into the PackageInstaller session before install() returns).
            cacheDir.listFiles { f -> f.name.startsWith("pikacord-") }?.forEach { it.deleteRecursively() }
        }
    }

    private fun setStage(stage: String) {
        Pipeline.set(PipelineState.Running(stage, null))
        lastProgressBucket = Int.MIN_VALUE
        notify(buildNotification(stage, null, true, null))
    }

    private fun setProgress(pct: Int) {
        val cur = Pipeline.state.value
        if (cur !is PipelineState.Running) return
        Pipeline.set(cur.copy(progress = pct))
        val bucket = pct / 2
        if (bucket == lastProgressBucket) return
        lastProgressBucket = bucket
        notify(buildNotification(cur.stage, pct, false, null))
    }

    private fun onInstallEvent(event: InstallEvent) {
        when (event) {
            is InstallEvent.NeedConfirm -> {
                Pipeline.set(PipelineState.AwaitingConfirm(event.intent))
                // Reuse the foreground notification as the confirm prompt: tapping opens the system dialog,
                // so the user can finish even after leaving the app.
                notify(buildNotification(getString(R.string.status_confirm_notif), null, false, event.intent))
            }
            InstallEvent.Success -> finish(
                PipelineState.Installed(getString(R.string.status_installed)),
                getString(R.string.status_installed_notif),
                ok = true,
            )
            is InstallEvent.Failure -> fail(event.message)
        }
    }

    private fun fail(message: String) =
        finish(PipelineState.Failed(message), getString(R.string.status_error, message), ok = false)

    private fun finish(state: PipelineState, notifText: String, ok: Boolean) {
        Pipeline.set(state)
        releaseWakeLock()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(notifText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notifText))
            .setContentIntent(openAppPendingIntent())
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID_DONE, notification)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notify(notification: Notification) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification)
    }

    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
    }

    private fun buildNotification(text: String, pct: Int?, indeterminate: Boolean, confirm: Intent?): Notification {
        val tap = if (confirm != null) {
            PendingIntent.getActivity(
                this, 1, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), piFlags(),
            )
        } else {
            openAppPendingIntent()
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(tap)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
        if (indeterminate || pct != null) builder.setProgress(100, pct ?: 0, indeterminate)
        return builder.build()
    }

    private fun piFlags() = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun openAppPendingIntent() = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        piFlags(),
    )

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pikacord:install").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        const val ACTION_RUN = "app.pikacord.manager.action.RUN"
        private const val CHANNEL_ID = "install_progress"
        private const val NOTIF_ID = 101
        private const val NOTIF_ID_DONE = 102
        private const val WAKE_LOCK_TIMEOUT_MS = 60 * 60 * 1000L
    }
}
