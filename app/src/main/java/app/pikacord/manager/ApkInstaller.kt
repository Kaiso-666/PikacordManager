package app.pikacord.manager

import android.app.Activity
 android.content.Intent
 android.content.pm.PackageInstaller
 android.net.Uri
 android.os.Build
 android.util.Log

object ApkInstaller {
    fun installApk(activity: Activity, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // For Android N-M, use FileProvider
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(
                    Uri.fromFile(apkFile),
                    "application/vnd.android.package-archive"
                )
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivity(intent)
        } else {
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(
                    Uri.parse("file://${apkFile.absolutePath}"),
                    "application/vnd.android.package-archive"
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
        }
    }
}