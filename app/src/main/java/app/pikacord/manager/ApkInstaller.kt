package app.pikacord.manager

import android.app.Activity
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

object ApkInstaller {
    /** Hands [apk] to the system package installer (user confirms the prompt). */
    fun install(activity: Activity, apk: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(intent)
    }
}
