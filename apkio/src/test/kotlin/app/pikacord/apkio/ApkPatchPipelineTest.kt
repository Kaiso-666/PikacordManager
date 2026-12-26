package app.pikacord.apkio

import app.pikacord.axml.AxmlEditor
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.StringReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Integration test against the real Discord 358.15 APKs, driven by CI system properties:
 * -Dapkio.base=<base.apk> -Dapkio.split=<config.en.apk> -Dapkio.outdir=<dir>
 * [-Dapkio.hbc=<pikacord.hbc>]. No-op when the base/split/outdir properties are absent.
 */
class ApkPatchPipelineTest {

    @Test
    fun patchPipelineWithRealApks() {
        val base = System.getProperty("apkio.base") ?: return
        val split = System.getProperty("apkio.split") ?: return
        val outdir = System.getProperty("apkio.outdir") ?: return
        val hbcAsset = System.getProperty("apkio.hbc")?.let { File(it) }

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
                "entries ${r.entriesBefore} -> ${r.entriesAfter}, size ${r.output.length()}B, hook=${r.hookPatched}")
            assertTrue("output exists: ${r.output}", r.output.length() > 0)
            assertTrue("zip valid: ${r.output}", r.entriesAfter > 0)
            assertTrue("at most META-INF sigs dropped", r.entriesBefore - r.entriesAfter <= 8)
        }
        assertEquals("hook only on base", true, results[0].hookPatched)
        assertEquals("hook not on split", false, results[1].hookPatched)

        // base: manifest package/label renamed, no stale signatures, manifest still parses.
        val baseOut = results[0].output
        ZipFile(baseOut).use { zf ->
            val names = zf.entries().asSequence().map { it.name }.toList()
            assertFalse("old JAR signature kept", names.any { DiscordPatchStep.isSignatureEntry(it) })
            assertTrue("resources.arsc present", names.contains("resources.arsc"))
            assertTrue("a dex present", names.any { it.endsWith(".dex") })
            assertFalse("split must not carry hbc", ZipFile(results[1].output).use { it.getEntry(LoaderPatch.HBC_ASSET_PATH) != null })

            val mf = zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes()
            val ed = AxmlEditor(mf)
            assertEquals("app.pikacord", ed.attrValue("manifest", "package"))
            assertEquals("Pikacord", ed.attrValue("application", "label"))
            assertNotNull("launcher activity kept", ed.attrValue("activity", "name"))
        }

        // split: package renamed too, split name intact.
        ZipFile(results[1].output).use { zf ->
            val ed = AxmlEditor(zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes())
            assertEquals("app.pikacord", ed.attrValue("manifest", "package"))
            assertEquals("config.en", ed.attrValue("manifest", "split"))
        }

        if (hbcAsset != null) {
            // 1) HBC asset present in base with exact bytes.
            ZipFile(baseOut).use { zf ->
                val e = zf.getEntry(LoaderPatch.HBC_ASSET_PATH)
                assertNotNull("assets/pikacord.hbc missing", e)
                assertTrue("hbc bytes match", hbcAsset.readBytes().contentEquals(zf.getInputStream(e).readBytes()))

                // 2) The dex hook was actually written: find the patched dex, decode the accessor.
                var checked = false
                for (e2 in zf.entries().asSequence().filter { it.name.startsWith("classes") && it.name.endsWith(".dex") }) {
                    val bytes = zf.getInputStream(e2).readBytes()
                    if (!String(bytes, Charsets.ISO_8859_1).contains(LoaderPatch.HBC_ASSET_URL)) continue
                    val tmp = File.createTempFile("verify-", ".dex")
                    try {
                        tmp.writeBytes(bytes)
                        val dex = DexFileFactory.loadDexFile(tmp, Opcodes.forApi(35))
                        val cls = dex.classes.first { it.definingClass == "Lcom/facebook/react/runtime/ReactInstance;" }
                        val target = cls.methods.first {
                            (it.accessFlags and 0x8) != 0 && it.returnType == "V" &&
                                it.parameterTypes.map { p -> p.toString() } == listOf(
                                    "Lcom/facebook/react/runtime/ReactInstance;",
                                    "Landroid/content/res/AssetManager;",
                                    "Ljava/lang/String;",
                                )
                        }
                        val impl = target.implementation!!
                        assertEquals("hook register count", 4, impl.registerCount)
                        val ins = impl.instructions.toList()
                        assertEquals("hook instruction count", 4, ins.size)
                        assertEquals(Opcode.CONST_STRING, ins[0].opcode)
                        assertEquals(LoaderPatch.HBC_ASSET_URL, (ins[0] as ReferenceInstruction).reference.let { (it as StringReference).string })
                        for (k in 1..2) {
                            assertEquals(Opcode.INVOKE_DIRECT, ins[k].opcode)
                            val ref = (ins[k] as ReferenceInstruction).reference as MethodReference
                            assertEquals("Lcom/facebook/react/runtime/ReactInstance;", ref.definingClass)
                            assertEquals("loadJSBundleFromAssets", ref.name)
                            assertEquals(listOf("Landroid/content/res/AssetManager;", "Ljava/lang/String;"), ref.parameterTypes.map { it.toString() })
                        }
                        assertEquals(Opcode.RETURN_VOID, ins[3].opcode)
                        checked = true
                    } finally {
                        tmp.delete()
                    }
                }
                assertTrue("patched dex with hook not found in ${baseOut.name}", checked)
            }
        }

        // PKCS12 round trip keeps the same key material (manager reuses one identity).
        val identity = SigningIdentity.generate()
        val loaded = SigningIdentity.fromPkcs12Bytes(identity.toPkcs12Bytes("pw".toCharArray()), "pw".toCharArray())
        assertEquals(identity.x509Certificate, loaded.x509Certificate)
        assertTrue(identity.privateKey.encoded.contentEquals(loaded.privateKey.encoded))
    }
}
