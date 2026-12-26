package app.pikacord.manager

import java.io.File

/** Turns an official Discord APK into a Pikacord-patched, signed APK. */
interface ApkPatcher {
    suspend fun patch(
        input: File,
        output: File,
        manifest: PikacordManifest,
        onStage: (String) -> Unit = {}
    )
}

class PatcherNotImplementedException(message: String) : Exception(message)

/**
 * Milestone 1 placeholder. Milestone 2 replaces this with the real pipeline:
 *  - binary AXML edit: package -> app.pikacord, label -> Pikacord, icon -> ours
 *  - add loader classesN.dex + loader assets (+ per-ABI .so when needed)
 *  - strip original signatures, align, sign (v2/v3) with the Pikacord key
 */
class StubPatcher : ApkPatcher {
    override suspend fun patch(
        input: File,
        output: File,
        manifest: PikacordManifest,
        onStage: (String) -> Unit
    ) {
        throw PatcherNotImplementedException("Patching engine not implemented yet (milestone 2).")
    }
}
