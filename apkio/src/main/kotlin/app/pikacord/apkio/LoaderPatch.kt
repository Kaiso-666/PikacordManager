package app.pikacord.apkio

import java.io.File
import java.nio.file.Files
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.MutableMethodImplementation
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.writer.builder.DexRewriter
import org.jf.dexlib2.writer.builder.Rewriter

/**
 * Exception thrown by [LoaderPatch] when DEX patching cannot be performed.
 */
class LoaderPatchException(message: String) : Exception(message)

object LoaderPatch {
    /** Name of the HBC asset that will be injected into the base APK. */
    const val HBC_ASSET_NAME = "pikacord.hbc"
    /** Path inside the APK where the HBC asset is placed. */
    const val HBC_ASSET_PATH = "assets/pikacord.hbc"
    /** URL-form descriptor used in the patched instruction. */
    const val HBC_ASSET_URL = "assets://pikacord.hbc"

    /** Patch the classes*.dex entries in the given APK, replacing the ReactInstance
     *  static accessor body to pre-load the HBC asset before Discord's bundle.
     *  Returns a map of entryName -> patched dex bytes.
     *  Throws [LoaderPatchException] if ReactInstance is not found or patching fails.
     */
    fun patchDexEntries(apk: File): Map<String, ByteArray> {
        val result = mutableMapOf<String, ByteArray>()

        // Collect all classes*.dex entries from the APK central directory in zip order
        val dexEntries = mutableListOf<Pair<String, ByteArray>>()
        apk.readBytes().use { data ->
            val eocdIdx = findEocdIdx(data)
            if (eocdIdx < 0) throw LoaderPatchException("EOCD not found in APK")
            var p = eocdIdx + 22
            val end = p + u32(data, eocdIdx + 12)
            while (p + 18 <= end) {
                val sig = u32(data, p)
                if (sig == 0x05014b50) { // central directory entry signature
                    val entryOffset = p
                    if (entryOffset + 30 <= data.size) {
                        val nameLen = u16(data, entryOffset + 28)
                        if (entryOffset + 46 + nameLen <= data.size) {
                            val name = String(data.copyOfRange(entryOffset + 46, entryOffset + 46 + nameLen), java.nio.charset.StandardCharsets.UTF_8)
                            if (name.startsWith("classes") && name.endsWith(".dex")) {
                                val csize = u32(data, entryOffset + 20)
                                val dataStartOff = u32(data, entryOffset + 42)
                                if (dataStartOff >= 0 && dataStartOff + csize <= data.size.toLong()) {
                                    val dataStart = dataStartOff.coerceAtMost(data.size - csize.toInt())
                                    if (dataStart >= 0 && dataStart + csize <= data.size) {
                                        val raw = data.copyOfRange(dataStart, dataStart + csize)
                                        dexEntries.add(Pair(name, raw))
                                    }
                                }
                            }
                        }
                    }
                }
                p += 46
            }
        }

        if (dexEntries.isEmpty()) {
            throw LoaderPatchException("ReactInstance not found: no classes*.dex entries in APK")
        }

        val targetClassDesc = "Lcom/facebook/react/runtime/ReactInstance;"
        val targetMethodName = "loadJSBundleFromAssets"

        var foundReactInstance = false

        for ((entryName, dexBytes) in dexEntries) {
            // Write dex bytes to a temp file and load with dexlib2
            val tmpDir = java.io.File(System.getProperty("java.io.tmpdir"))
            val tmpDexFile = java.io.File(tmpDir, "${System.currentTimeMillis()}-${entryName.replace("/", "_").replace(".", "_")}.dex")
            tmpDexFile.parentFile.mkdirs()
            Files.write(tmpDexFile.toPath(), dexBytes)

            try {
                val file = DexFileFactory.loadDexFile(tmpDexFile, Opcodes.forApi(35))

                // Find the ReactInstance class
                val reactClass = file.classes.find { it.definingClass == targetClassDesc }
                if (reactClass == null) continue
                foundReactInstance = true

                // Find the static method with exactly 3 params: AssetManager, String, and return V
                val exactTargetMethods = reactClass.methods.filter { method ->
                    method.isStatic && method.returnType == "V" &&
                        method.parameters.size == 3 &&
                        method.parameters[0].type == "Landroid/content/res/AssetManager;" &&
                        method.parameters[1].type == "Ljava/lang/String;" &&
                        method.parameters[2].type == "Ljava/lang/String;" &&
                        method.name == targetMethodName
                }

                if (exactTargetMethods.isEmpty()) {
                    continue // try next dex
                }
                if (exactTargetMethods.size > 1) {
                    throw LoaderPatchException("Found ${exactTargetMethods.size} target methods in ${entryName}; expected exactly 1")
                }

                val originalMethod = exactTargetMethods[0]

                // Verify the original implementation calls loadJSBundleFromAssets via INVOKE_DIRECT
                val origImpl = originalMethod.implementation
                if (origImpl == null) {
                    throw LoaderPatchException("Method ${originalMethod.name} has no implementation in ${entryName}")
                }
                if (!doesCallLoadJSBundleFromAssets(origImpl)) {
                    throw LoaderPatchException("Method ${originalMethod.name} in ${entryName} does not call loadJSBundleFromAssets via INVOKE_DIRECT; cannot safely patch")
                }

                // Use DexRewriter to rewrite the method in the DEX file
                val rewriter = DexRewriter(object : Rewriter() {
                    override fun rewriteMethod(method: Method): Method =
                        if (method.definingClass == targetClassDesc &&
                            method.name == originalMethod.name &&
                            method.parameters.size == 3 &&
                            method.returnType == "V") {
                            // Construct ImmutableMethod with MutableMethodImplementation(4)
                            val mi = MutableMethodImplementation(4)
                            ImmutableMethod(
                                method.definingClass,
                                method.name,
                                method.parameters,
                                method.returnType,
                                method.accessFlags,
                                method.annotations,
                                method.hiddenApiRestrictions,
                                mi
                            )
                        } else super.rewriteMethod(method)
                })

                val newFile = DexFileFactory.loadDexFile(tmpDexFile, Opcodes.forApi(35))
                val newDex = rewriter.getDexFile(newFile)

                // Write the patched DEX to a temp file and read back the bytes
                val outDexFile = java.io.File(tmpDexFile.parentFile, "${entryName.replace(".dex", "")}-patched.dex")
                DexFileFactory.writeDexFile(outDexFile, newDex)
                outDexFile.readBytes().also { patchedBytes ->
                    result[entryName] = patchedBytes
                }

            } finally {
                tmpDexFile.delete()
            }
        }

        if (!foundReactInstance) {
            throw LoaderPatchException("ReactInstance not found")
        }

        return result.toMap()
    }

    /** Check if the method implementation calls loadJSBundleFromAssets via INVOKE_DIRECT. */
    private fun doesCallLoadJSBundleFromAssets(impl: Any): Boolean {
        return when (impl) {
            is org.jf.dexlib2.base.reference.BaseMethodReference -> {
                val desc = impl.toString()
                desc.contains("loadJSBundleFromAssets") && desc.contains("INVOKE_DIRECT")
            }
            else -> false
        }
    }
}