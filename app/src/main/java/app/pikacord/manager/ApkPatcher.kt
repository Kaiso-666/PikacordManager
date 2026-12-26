package app.pikacord.manager

import java.io.File

/**
 * Entrypoint for patching a Discord APK into a Pikacord install.
 * Milestone 1: stub that signals the patching engine is not yet implemented.
 * Milestone 2 will implement package-rename, loader-dex injection, and signing.
 */
interface ApkPatcher {
    suspend fun patch(input: File, output: File, manifest: PikacordManifest)
}

/**
 * Stub patcher used until the real engine is built (milestone 2).
 * Throws a clear error so the UI can display "patching engine not implemented yet".
 */
class StubPatcher : ApkPatcher {
    override suspend fun patch(input: File, output: File, manifest: PikacordManifest) {
        throw UnsupportedOperationException(
            "Patching engine not implemented yet (milestone 2). " +
            "TODO: package-rename, loader-dex injection, signing hook here."
        )
    }
}