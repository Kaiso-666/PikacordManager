package app.pikacord.manager

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * The official Discord install already on this phone (base + every installed split).
 * Patching from it keeps the exact version, ABI, density, language splits, dex and native code
 * of the stock app that already runs on this device, so there is nothing big to download and the
 * loader hook lands in the same ReactInstance class the device actually executes.
 *
 * A copy is also kept in the manager's private storage ([snapshot]) so we can still patch the
 * same files after the user uninstalls the official Discord app (needed when the patched build
 * keeps package `com.discord` and must be installed fresh in its place).
 */
data class InstalledDiscord(
    val versionName: String,
    val versionCode: Long,
    val base: File,
    val splits: List<File>,
    val fromBackup: Boolean = false,
    /** True when this base already contains assets/pikacord.hbc (a Pikacord build, not stock Discord). */
    val patched: Boolean = false,
) {
    companion object {
        const val PACKAGE = "com.discord"
        private const val BACKUP_DIR = "discord-source"
        private const val META = "meta.json"

        fun isInstalled(context: Context): Boolean = fromPackage(context) != null

        /**
         * Source files to patch: a saved copy of stock Discord when we have one, otherwise the
         * installed package (stock or an earlier Pikacord build). Null when neither is usable.
         */
        fun find(context: Context): InstalledDiscord? {
            val pkg = fromPackage(context)
            val backup = fromBackup(context)
            return when {
                pkg != null && !pkg.patched -> pkg
                backup != null -> backup
                else -> pkg
            }
        }

        /** Null when Discord is absent, hidden from us (package visibility) or unreadable. */
        fun fromPackage(context: Context): InstalledDiscord? {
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
                patched = containsEntry(base, "assets/pikacord.hbc"),
            )
        }

        /** Copies base + splits into private storage once per Discord version. False on failure. */
        fun snapshot(context: Context, src: InstalledDiscord): Boolean {
            if (src.fromBackup) return true
            val dir = File(context.filesDir, BACKUP_DIR)
            val existing = fromBackup(context)
            if (existing != null && existing.versionCode == src.versionCode &&
                existing.base.length() == src.base.length() &&
                existing.splits.size == src.splits.size &&
                existing.splits.zip(src.splits).all { (a, b) -> a.length() == b.length() }
            ) return true
            return runCatching {
                if (dir.exists()) dir.deleteRecursively()
                dir.mkdirs()
                val baseDst = File(dir, "base.apk")
                copy(src.base, baseDst)
                val splitNames = mutableListOf<String>()
                src.splits.forEachIndexed { i, split ->
                    val name = "split-$i.apk"
                    copy(split, File(dir, name))
                    splitNames.add(name)
                }
                val meta = JSONObject()
                    .put("versionName", src.versionName)
                    .put("versionCode", src.versionCode)
                    .put("base", baseDst.name)
                    .put("splits", org.json.JSONArray(splitNames))
                File(dir, META).writeText(meta.toString(), Charsets.UTF_8)
                readableApk(baseDst) && splitNames.all { readableApk(File(dir, it)) }
            }.getOrDefault(false).also { if (!it) runCatching { dir.deleteRecursively() } }
        }

        private fun fromBackup(context: Context): InstalledDiscord? {
            val dir = File(context.filesDir, BACKUP_DIR)
            val metaFile = File(dir, META)
            if (!metaFile.isFile) return null
            return runCatching {
                val meta = JSONObject(metaFile.readText(Charsets.UTF_8))
                val base = File(dir, meta.getString("base"))
                val arr = meta.getJSONArray("splits")
                val splits = (0 until arr.length()).map { File(dir, arr.getString(it)) }
                if (!readableApk(base) || splits.any { !readableApk(it) }) return null
                InstalledDiscord(
                    versionName = meta.optString("versionName", "?"),
                    versionCode = meta.optLong("versionCode"),
                    base = base,
                    splits = splits,
                    fromBackup = true,
                )
            }.getOrNull()
        }

        private fun copy(src: File, dst: File) {
            src.inputStream().use { input ->
                dst.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
        }

        /** True when the APK can actually be opened (world-readable /data/app files, readable zip). */
        private fun readableApk(file: File): Boolean = containsEntry(file, "AndroidManifest.xml")

        private fun containsEntry(file: File, entry: String): Boolean =
            file.isFile && runCatching {
                ZipFile(file).use { it.getEntry(entry) != null }
            }.getOrDefault(false)
    }
}
