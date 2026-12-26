package app.pikacord.apkio

import app.pikacord.axml.AxmlEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Integration test against the real Discord 358.15 APKs, driven by CI system properties:
 * -Dapkio.base=<base.apk> -Dapkio.split=<config.en.apk> -Dapkio.outdir=<dir>.
 * No-op when the properties are absent.
 * Optional -Dapkio.hbc=<path> to patch the ReactInstance accessor with the HBC hook.
 */
class ApkPatchPipelineTest {

    @Test
    fun patchPipelineWithRealApks() {
        val base = System.getProperty("apkio.base") ?: return
        val split = System.getProperty("apkio.split") ?: return
        val outdir = System.getProperty("apkio.outdir") ?: return

        val hbc = System.getProperty("apkio.hbc")
        val hbcAsset = hbc?.let { File(it) }

        val outDir = File(outdir).apply { mkdirs() }
        val step = DiscordPatchStep(SigningIdentity.generate())
        val results = step.patchAll(
            base = File(base),
            splits = listOf(File(split)),
            outDir = outDir,
            patch = DiscordPatchStep.ManifestPatch(),
            hbcAsset = hbcAsset,
        )

        for (r in results) {
            println("patched ${r.input.name}: pkg ${r.oldPackage} -> ${r.newPackage}, " +
                "entries ${r.entriesBefore} -> ${r.entriesAfter}, size ${r.output.length()}B, hookPatched=${r.hookPatched}")
            assertTrue("output exists: ${r.output}", r.output.length() > 0)
            assertTrue("zip valid: ${r.output}", r.entriesAfter > 0)
            assertEquals("entry count changed unexpectedly (only META-INF sigs may drop)", r.entriesBefore - r.entriesAfter <= 8, true)
        }

        // When HBC hook was applied, verify the patched base contains the HBC asset.
        val baseOut = results[0].output
        if (hbcAsset != null) {
            // Verify HBC asset is present in the patched APK
            ZipFile(baseOut).use { zf ->
                val hbcEntry = zf.getEntry(LoaderPatch.HBC_ASSET_PATH) ?: throw AssertionError("HBC asset not found in patched APK")
                val hbcBytes = zf.getInputStream(hbcEntry).readBytes()
                assertEquals("HBC asset bytes match", hbcAsset.readBytes(), hbcBytes)
            }
        }

        // base: manifest package/name renamed, label set, no stale signatures, manifest still parses.
        val baseOut = results[0].output
        ZipFile(baseOut).use { zf ->
            val names = zf.entries().asSequence().map { it.name }.toList()
            assertFalse("old JAR signature kept", names.any { DiscordPatchStep.isSignatureEntry(it) })
            assertTrue("resources.arsc present", names.contains("resources.arsc"))
            assertTrue("a dex present", names.any { it.endsWith(".dex") })

            val mf = zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes()
            val ed = AxmlEditor(mf)
            assertEquals("app.pikacord", ed.attrValue("manifest", "package"))
            assertEquals("Pikacord", ed.attrValue("application", "label"))
            assertNotNull("launcher activity kept", ed.attrValue("activity", "name"))
        }

        // split: package renamed too, split name intact.
        val splitOut = results[1].output
        ZipFile(splitOut).use { zf ->
            val mf = zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes()
            val ed = AxmlEditor(mf)
            assertEquals("app.pikacord", ed.attrValue("manifest", "package"))
            assertEquals("config.en", ed.attrValue("manifest", "split"))
        }

        // PKCS12 round trip keeps the same key material (manager reuses one identity).
        val identity = SigningIdentity.generate()
        val loaded = SigningIdentity.fromPkcs12Bytes(identity.toPkcs12Bytes("pw".toCharArray()), "pw".toCharArray())
        assertEquals(identity.x509Certificate, loaded.x509Certificate)
        assertTrue(identity.privateKey.encoded.contentEquals(loaded.privateKey.encoded))
    }
}
