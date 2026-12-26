package app.pikacord.manager

import android.content.Context
import java.io.File
import java.util.zip.ZipFile

/**
 * The official Discord install already on this phone (base + every installed split).
 * Patching from it keeps the exact version, ABI, density, language splits, dex and native code
 * of the stock app that already runs on this device, so there is nothing big to download and the
 * loader hook lands in the same ReactInstance class the device actually executes.
 */
data class InstalledDiscord(
    val versionName: String,
    val versionCode: Long,
    val base: File,
    val splits: List<File>,
) {
    companion object {
        const val PACKAGE = "com.discord"

        /**
         * Null when Discord is not installed, is hidden from us (package visibility) or its APK
         * files cannot be opened; the caller then falls back to the pinned download.
         */
        fun find(context: Context): InstalledDiscord? {
            val pm = context.packageManager
            val info = runCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(PACKAGE, 0)
            }.getOrNull() ?: return null
            val app = info.applicationInfo ?: return null
            val base = app.sourceDir?.takeIf { it.isNotBlank() }?.let(::File) ?: return null

            val splitPaths = LinkedHashSet<String>()
            app.splitSourceDirs?.forEach { if (!it.isNullOrBlank()) splitPaths.add(it) }
            app.splitPublicSourceDirs?.forEach { if (!it.isNullOrBlank()) splitPaths.add(it) }
            val splits = splitPaths
                .map(::File)
                .filter { it.absolutePath != base.absolutePath }
                .distinctBy { it.absolutePath }

            if (!readableApk(base) || splits.any { !readableApk(it) }) return null
            return InstalledDiscord(
                versionName = info.versionName ?: "?",
                versionCode = info.longVersionCode,
                base = base,
                splits = splits,
            )
        }

        /** True when the APK can actually be opened (world-readable /data/app files, readable zip). */
        private fun readableApk(file: File): Boolean =
            file.isFile && runCatching {
                ZipFile(file).use { it.getEntry("AndroidManifest.xml") != null }
            }.getOrDefault(false)
    }
}
