package app.pikacord.manager

import android.content.Context
import android.os.Build
import app.pikacord.apkio.DiscordPatchStep
import app.pikacord.apkio.SigningIdentity
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * On-device pipeline: patch the Discord APKs into Pikacord (manifest rename, HBC asset + dex
 * loader hook, rebuild/align, v2+v3 sign). Source of the Discord parts is the official app
 * already installed on the phone (exact device-compatible build, all splits); only if that is
 * absent or cannot be patched do we download the manifest's pinned Discord parts instead.
 * The Pikacord HBC always comes from the manifest (sha256/size checked).
 * Everything heavy runs on [Dispatchers.IO]; memory stays flat because ZipRebuilder streams.
 */
class ApkPatcher(private val context: Context) {

    data class Outcome(val apks: List<File>, val discordVersion: String)

    suspend fun prepare(
        manifest: PikacordManifest,
        workDir: File,
        onStage: (String) -> Unit,
        onProgress: (Int) -> Unit = {},
    ): Outcome = withContext(Dispatchers.IO) {
        workDir.mkdirs()

        // hbc is null when the manifest omits it (bundle-less repackage, used to bisect loader issues).
        val hbc = manifest.hbc?.let { fetchHbc(it, manifest.assetUrl, workDir, onStage) }
        if (hbc == null) onStage("No Pikacord bundle in manifest — repackaging Discord only…")

        val installed = InstalledDiscord.find(context)
        if (installed != null) {
            if (!installed.fromBackup && !installed.patched) {
                onStage("Saving a copy of your Discord files…")
                runCatching { InstalledDiscord.snapshot(context, installed) }
            }
            val source = if (installed.fromBackup) "saved" else "installed"
            onStage("Using your $source Discord ${installed.versionName} (${installed.splits.size + 1} parts)…")
            val attempt = runCatching {
                patchParts(installed.base, installed.splits, hbc, manifest.keepPackage, workDir)
            }
            if (attempt.isSuccess) {
                return@withContext Outcome(attempt.getOrThrow(), installed.versionName)
            }
            val why = attempt.exceptionOrNull()?.message ?: "unknown error"
            onStage("Installed Discord ${installed.versionName} can't be patched ($why) — using pinned ${manifest.discord.version}…")
        }

        val d = manifest.discord
        val abiKey = abiCandidates().firstOrNull { d.parts.containsKey(it) }
            ?: throw IllegalStateException("manifest has no ABI split for ${Build.SUPPORTED_ABIS.joinToString()}")
        val partNames = listOf("base", "config.en", "config.xxhdpi", abiKey)

        val partFiles = LinkedHashMap<String, File>()
        for (part in partNames) {
            val info = d.parts[part] ?: throw IllegalStateException("manifest is missing part '$part'")
            val dest = File(workDir, "dl-$part.apk")
            if (!isValid(dest, info.size, info.sha256)) {
                dest.delete()
                onStage("Downloading $part (${formatMb(info.size)})…")
                Downloader.download(d.partUrl(part), dest) { done, total ->
                    val tot = if (total > 0) total else info.size
                    if (tot > 0) onProgress(((done * 100) / tot).toInt().coerceIn(0, 100))
                }
                onProgress(0)
                if (!isValid(dest, info.size, info.sha256)) {
                    try {
                        verifyOrThrow(dest, part, info.size, info.sha256)
                    } finally {
                        dest.delete()
                    }
                }
            }
            partFiles[part] = dest
        }

        val results = patchParts(
            base = partFiles["base"]!!,
            splits = partNames.drop(1).map { partFiles[it]!! },
            hbc = hbc,
            keepPackage = manifest.keepPackage,
            workDir = workDir,
        )
        Outcome(results, d.version)
    }

    private suspend fun fetchHbc(hb: BundleFile, assetUrl: String, workDir: File, onStage: (String) -> Unit): File {
        val name = assetUrl.substringAfterLast('/').ifBlank { "pikacord.hbc" }
        val hbc = File(workDir, name)
        // Verify HBC size/sha256 from the manifest before proceeding; give a clear error
        // instead of silently installing a corrupt bundle.
        return verifyHbc(hbc, hb, onStage)
    }

    /** Runs signing identity load + patch/sign; returns the patched APKs (base first). */
    private fun patchParts(base: File, splits: List<File>, hbc: File?, keepPackage: Boolean, workDir: File): List<File> {
        val identity = loadOrCreateIdentity()
        val outDir = File(workDir, "out")
        if (outDir.exists()) outDir.deleteRecursively()
        outDir.mkdirs()
        val icon = PikacordIcon.chosen(context)
        val iconReplacements = PikacordIcon.loadReplacements(context, icon)
        val results = DiscordPatchStep(identity).patchAll(
            base = base,
            splits = splits,
            outDir = outDir,
            patch = DiscordPatchStep.ManifestPatch(keepOriginalPackage = keepPackage),
            hbcAsset = hbc,
            iconReplacements = iconReplacements,
        )
        if (iconReplacements.isNotEmpty()) PikacordIcon.markApplied(context, icon)
        return results.map { it.output }
    }

    /** Throws a descriptive IllegalStateException when [file] fails the manifest size/sha256 check. */
    private fun verifyOrThrow(file: File, label: String, size: Long, sha256: String) {
        val actualSize = file.length()
        val sizeOk = size <= 0 || actualSize == size
        val actualSha = if (sha256.isNotEmpty()) Downloader.sha256Sync(file) else ""
        val shaOk = sha256.isEmpty() || actualSha.equals(sha256, ignoreCase = true)
        if (sizeOk && shaOk) return
        val expectedSha = sha256.ifBlank { "missing" }
        val gotSha = actualSha.ifBlank { "missing" }
        val detail = when {
            !sizeOk && !shaOk ->
                "size mismatch (expected $size bytes, got $actualSize) and SHA-256 mismatch (expected $expectedSha, got $gotSha)"
            !sizeOk -> "size mismatch (expected $size bytes, got $actualSize)"
            else -> "SHA-256 mismatch (expected $expectedSha, got $gotSha)"
        }
        throw IllegalStateException("$label verification failed: $detail")
    }

    /** Downloads the HBC if missing/stale and verifies it against the manifest before patching. */
    private suspend fun verifyHbc(hbc: File, expected: BundleFile, onStage: (String) -> Unit): File {
        if (!isValid(hbc, expected.size, expected.sha256)) {
            hbc.delete()
            onStage("Downloading Pikacord loader (${expected.size} bytes)…")
            Downloader.download(expected.url, hbc) { _, _ -> }
            if (!isValid(hbc, expected.size, expected.sha256)) {
                try {
                    verifyOrThrow(hbc, "Pikacord loader bundle", expected.size, expected.sha256)
                } finally {
                    hbc.delete()
                }
            }
        }
        return hbc
    }

    private fun abiCandidates(): List<String> = Build.SUPPORTED_ABIS.mapNotNull {
        when (it) {
            "arm64-v8a" -> "config.arm64_v8a"
            "armeabi-v7a" -> "config.armeabi_v7a"
            "x86" -> "config.x86"
            "x86_64" -> "config.x86_64"
            else -> null
        }
    }

    private fun isValid(file: File, size: Long, sha256: String): Boolean {
        if (!file.isFile) return false
        if (size > 0 && file.length() != size) return false
        if (sha256.isNotEmpty() && !Downloader.sha256Sync(file).equals(sha256, ignoreCase = true)) return false
        return true
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1) String.format("%.1f MB", mb) else "$bytes B"
    }

    private fun loadOrCreateIdentity(): SigningIdentity {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val file = File(context.filesDir, "signing.p12")
        var pw = prefs.getString(KEY_PW, null)
        if (file.isFile && pw != null) {
            try {
                return SigningIdentity.fromPkcs12Bytes(file.readBytes(), pw.toCharArray())
            } catch (e: Exception) {
                file.delete() // unreadable/corrupt -> regenerate
            }
        }
        if (pw == null) {
            pw = randomHex(16)
            prefs.edit().putString(KEY_PW, pw).apply()
        }
        val identity = SigningIdentity.generate()
        file.writeBytes(identity.toPkcs12Bytes(pw.toCharArray()))
        return identity
    }

    private fun randomHex(count: Int): String {
        val bytes = ByteArray(count)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val PREFS = "pikacord"
        private const val KEY_PW = "signing_pw"
    }
}
