package app.pikacord.apkio

import app.pikacord.axml.AxmlEditor
import java.io.File

/**
 * Orchestrates the offline part of the Pikacord patch: manifest rewrite ->
 * ZIP rebuild (old signatures + signing block dropped, 16 KiB alignment) -> v2+v3 signing.
 * Used by the CI integration test and later by the Android manager.
 */
class DiscordPatchStep(private val identity: SigningIdentity) {

    data class ManifestPatch(
        val newPkg: String = "app.pikacord",
        /** Only set once the loader dex that defines this class is present. */
        val wrapperApplication: String? = null,
        val newLabel: String = "Pikacord",
    )

    data class PatchResult(
        val input: File,
        val output: File,
        val oldPackage: String,
        val newPackage: String,
        val entriesBefore: Int,
        val entriesAfter: Int,
    )

    fun patch(apk: File, outDir: File, patch: ManifestPatch = ManifestPatch()): PatchResult {
        outDir.mkdirs()

        val manifestBytes = readManifest(apk)
            ?: throw IllegalArgumentException("APK has no AndroidManifest.xml: ${apk.name}")
        val editor = AxmlEditor(manifestBytes)
        val oldPkg = editor.attrValue("manifest", "package")
            ?: throw IllegalArgumentException("manifest has no package: ${apk.name}")
        editor.renameManifest(
            oldPkg = oldPkg,
            newPkg = patch.newPkg,
            wrapperApplication = patch.wrapperApplication,
            newLabel = patch.newLabel,
        )

        val rebuilt = File(outDir, "${apk.nameWithoutExtension}-rebuilt.apk")
        val zipOpts = ZipRebuilder.Options(
            replacements = mapOf(MANIFEST_ENTRY to editor.toByteArray()),
            drop = ::isSignatureEntry,
        )
        try {
            ZipRebuilder().rebuild(apk, rebuilt, zipOpts)
            val entriesAfter = countEntries(rebuilt)
            val output = File(outDir, "${apk.nameWithoutExtension}-patched.apk")
            ApkSigning.sign(rebuilt, output, identity)
            return PatchResult(
                input = apk,
                output = output,
                oldPackage = oldPkg,
                newPackage = patch.newPkg,
                entriesBefore = countEntries(apk),
                entriesAfter = entriesAfter,
            )
        } finally {
            rebuilt.delete()
        }
    }

    fun patchAll(
        base: File,
        splits: List<File> = emptyList(),
        outDir: File,
        patch: ManifestPatch = ManifestPatch(),
    ): List<PatchResult> = (listOf(base) + splits).map { patch(it, outDir, patch) }

    private fun countEntries(apk: File): Int {
        var n = 0
        java.util.zip.ZipFile(apk).use { zf ->
            val e = zf.entries()
            while (e.hasMoreElements()) {
                e.nextElement()
                n++
            }
        }
        return n
    }

    private fun readManifest(apk: File): ByteArray? {
        java.util.zip.ZipFile(apk).use { zf ->
            val entry = zf.getEntry(MANIFEST_ENTRY) ?: return null
            return zf.getInputStream(entry).use { it.readBytes() }
        }
    }

    companion object {
        const val MANIFEST_ENTRY = "AndroidManifest.xml"

        /** Old JAR signatures; apksig v2/v3 replaces them with the APK Signing Block. */
        fun isSignatureEntry(name: String): Boolean {
            if (!name.startsWith("META-INF/", ignoreCase = true)) return false
            val upper = name.uppercase()
            return upper == "META-INF/MANIFEST.MF" ||
                upper.endsWith(".SF") || upper.endsWith(".RSA") ||
                upper.endsWith(".DSA") || upper.endsWith(".EC")
        }
    }
}
