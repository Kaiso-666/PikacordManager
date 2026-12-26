package app.pikacord.manager

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/** Events reported by [InstallResultReceiver] for the running PackageInstaller session. */
sealed interface InstallEvent {
    /** The system wants the user to confirm; [intent] is the installer activity to launch. */
    data class NeedConfirm(val intent: Intent) : InstallEvent
    data object Success : InstallEvent
    data class Failure(val message: String) : InstallEvent
}

/** Installs the patched base + split APKs in one PackageInstaller session (no root). */
object ApkInstaller {
    /** Set by InstallService; invoked on the main thread by InstallResultReceiver. */
    @Volatile
    var resultListener: ((InstallEvent) -> Unit)? = null

    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** [apks] must list the base APK first, then the splits. */
    fun install(context: Context, apks: List<File>) {
        require(apks.isNotEmpty()) { "no APKs to install" }
        val installer = context.packageManager.packageInstaller
        val total = apks.sumOf { it.length() }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setSize(total)
        }
        val sessionId = installer.createSession(params)
        val session = installer.openSession(sessionId)
        try {
            apks.forEachIndexed { index, file ->
                val name = if (index == 0) "base.apk" else "split-${index}.apk"
                file.inputStream().use { input ->
                    session.openWrite(name, 0, file.length()).use { out ->
                        input.copyTo(out, 64 * 1024)
                        out.flush()
                        session.fsync(out)
                    }
                }
            }
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
            val pi = PendingIntent.getBroadcast(
                context, sessionId,
                Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName),
                flags
            )
            session.commit(pi.intentSender)
        } catch (t: Throwable) {
            runCatching { session.abandon() }
            throw t
        } finally {
            runCatching { session.close() }
        }
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val listener = ApkInstaller.resultListener
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmIntent(intent)
                when {
                    confirm == null -> listener?.invoke(InstallEvent.Failure("installer returned no confirmation intent"))
                    listener != null -> listener.invoke(InstallEvent.NeedConfirm(confirm))
                    else -> runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> listener?.invoke(InstallEvent.Success)
            else -> listener?.invoke(InstallEvent.Failure("status $status: $message"))
        }
    }

    private fun confirmIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }
}
