package app.pikacord.apkio

import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.builder.instruction.BuilderInstruction21c
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.rewriter.DexRewriter
import org.jf.dexlib2.rewriter.MethodRewriter
import org.jf.dexlib2.rewriter.Rewriter
import org.jf.dexlib2.rewriter.RewriterModule
import org.jf.dexlib2.rewriter.Rewriters
import org.jf.dexlib2.Opcode
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

class LoaderPatchException(message: String) : Exception(message)

/**
 * Loader hook for Discord's bridgeless React Native (verified on 358.15):
 * `ReactInstance` holds private native `loadJSBundleFromAssets(AssetManager, String)` and a
 * static synthetic accessor `(ReactInstance, AssetManager, String)V` that forwards to it. The
 * accessor is replaced with: load `assets://pikacord.hbc` first, then load the original asset.
 * Our HBC runs in the same Hermes runtime, before Discord's bundle evaluates, so the bundle's
 * entry contract (hooking `__r`/`__d` setters) applies.
 */
object LoaderPatch {
    const val HBC_ASSET_NAME = "pikacord.hbc"
    const val HBC_ASSET_PATH = "assets/pikacord.hbc"
    const val HBC_ASSET_URL = "assets://pikacord.hbc"

    private const val REACT_INSTANCE = "Lcom/facebook/react/runtime/ReactInstance;"
    private const val LOAD_ASSETS = "loadJSBundleFromAssets"
    private const val ASSET_MANAGER = "Landroid/content/res/AssetManager;"
    private const val STRING = "Ljava/lang/String;"
    private const val ACC_STATIC = 0x8
    private var opcodesCache: Opcodes? = null
    private val opcodes: Opcodes
        get() = opcodesCache ?: Opcodes.forApi(35).also { opcodesCache = it }

    /**
     * Returns `entryName -> patched dex bytes` for the classes*.dex entry containing the hook
     * target. Throws [LoaderPatchException] when the target cannot be located or patched.
     */
    fun patchDexEntries(apk: File): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        val tmpDir = File(System.getProperty("java.io.tmpdir") ?: ".", "pikacord-loader").apply { mkdirs() }
        ZipFile(apk).use { zf ->
            val dexNames = zf.entries().asSequence().map { it.name }
                .filter { it.startsWith("classes") && it.endsWith(".dex") }.toList()
            for (name in dexNames) {
                var bytes: ByteArray? = zf.getInputStream(zf.getEntry(name)).use { it.readBytes() }
                if (!containsAscii(bytes!!, REACT_INSTANCE)) continue
                val patched = patchDex(name, bytes!!, tmpDir)
                if (patched != null) result[name] = patched
                bytes = null
            }
        }
        if (result.isEmpty()) throw LoaderPatchException(
            "loader hook target not found: no classes*.dex has a static $REACT_INSTANCE accessor ($REACT_INSTANCE, $ASSET_MANAGER, $STRING)V"
        )
        return result
    }

    private fun patchDex(name: String, bytes: ByteArray, tmpDir: File): ByteArray? {
        val inFile = File.createTempFile("in-", ".dex", tmpDir)
        val outFile = File.createTempFile("out-", ".dex", tmpDir)
        try {
            inFile.writeBytes(bytes)
            val dex = DexFileFactory.loadDexFile(inFile, opcodes)
            val cls = dex.classes.firstOrNull { it.definingClass == REACT_INSTANCE } ?: return null
            val targets = cls.methods.filter { isTarget(it) }
            if (targets.isEmpty()) return null
            if (targets.size > 1) throw LoaderPatchException("$name: ${targets.size} hook accessors found, expected 1")
            val target = targets[0]
            if (!forwardsToNativeLoad(target)) throw LoaderPatchException(
                "$name: ${target.name} does not invoke-direct $LOAD_ASSETS; refusing to patch"
            )
            val targetSig = target.parameterTypes.map { it.toString() }

            val module = object : RewriterModule() {
                override fun getMethodRewriter(rewriters: Rewriters): Rewriter<Method> = object : Rewriter<Method> {
                    override fun rewrite(value: Method): Method {
                        val hit = value.definingClass == REACT_INSTANCE &&
                            value.name == target.name &&
                            (value.accessFlags and ACC_STATIC) != 0 &&
                            value.returnType == "V" &&
                            value.parameterTypes.map { it.toString() } == targetSig
                        return if (hit) {
                            ImmutableMethod(
                                value.definingClass, value.name, value.parameters, value.returnType,
                                value.accessFlags, value.annotations, value.hiddenApiRestrictions, hookImpl(),
                            )
                        } else {
                            MethodRewriter(rewriters).rewrite(value)
                        }
                    }
                }
            }
            val newDex = DexRewriter(module).dexFileRewriter.rewrite(dex)
            DexFileFactory.writeDexFile(outFile.absolutePath, newDex)
            return outFile.readBytes()
        } finally {
            inFile.delete()
            outFile.delete()
        }
    }

    /** Static, returns void, params exactly (ReactInstance, AssetManager, String). */
    private fun isTarget(m: Method): Boolean =
        m.definingClass == REACT_INSTANCE &&
            (m.accessFlags and ACC_STATIC) != 0 &&
            m.name != "<clinit>" &&
            m.returnType == "V" &&
            m.parameterTypes.size == 3 &&
            m.parameterTypes[0].toString() == REACT_INSTANCE &&
            m.parameterTypes[1].toString() == ASSET_MANAGER &&
            m.parameterTypes[2].toString() == STRING

    private fun forwardsToNativeLoad(m: Method): Boolean {
        val impl = m.implementation ?: return false
        for (ins in impl.instructions) {
            if (ins.opcode != Opcode.INVOKE_DIRECT || ins !is ReferenceInstruction) continue
            val ref = ins.reference
            if (ref is MethodReference && ref.definingClass == REACT_INSTANCE && ref.name == LOAD_ASSETS &&
                ref.parameterTypes.size == 2 && ref.parameterTypes[0].toString() == ASSET_MANAGER &&
                ref.parameterTypes[1].toString() == STRING
            ) return true
        }
        return false
    }

    /**
     * 4 registers, 3 ins (v1=ReactInstance, v2=AssetManager, v3=String), v0 scratch:
     *   const-string v0, HBC_ASSET_URL
     *   invoke-direct {v1, v2, v0}, ReactInstance->loadJSBundleFromAssets(AssetManager, String)V
     *   invoke-direct {v1, v2, v3}, ReactInstance->loadJSBundleFromAssets(AssetManager, String)V
     *   return-void
     */
    private fun hookImpl(): MutableMethodImplementation {
        val loadRef = ImmutableMethodReference(REACT_INSTANCE, LOAD_ASSETS, listOf(ASSET_MANAGER, STRING), "V")
        val impl = MutableMethodImplementation(4)
        impl.addInstruction(BuilderInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference(HBC_ASSET_URL)))
        impl.addInstruction(BuilderInstruction35c(Opcode.INVOKE_DIRECT, 3, 1, 2, 0, 0, 0, loadRef))
        impl.addInstruction(BuilderInstruction35c(Opcode.INVOKE_DIRECT, 3, 1, 2, 3, 0, 0, loadRef))
        impl.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        return impl
    }

    private fun containsAscii(haystack: ByteArray, needle: String): Boolean {
        val n = needle.toByteArray(StandardCharsets.US_ASCII)
        if (n.isEmpty() || haystack.size < n.size) return false
        outer@ for (i in 0..haystack.size - n.size) {
            if (haystack[i] != n[0]) continue
            for (j in 1 until n.size) if (haystack[i + j] != n[j]) continue@outer
            return true
        }
        return false
    }
}
