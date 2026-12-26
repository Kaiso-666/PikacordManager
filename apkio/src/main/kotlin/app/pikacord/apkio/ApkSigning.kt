package app.pikacord.apkio

import com.android.apksig.ApkSigner
import java.io.File

/**
 * Wrapper around Google's apksig library to sign APKs with v2+v3 schemes
 * (v1 disabled), using a self-signed [SigningIdentity].
 */
object ApkSigning {

    /**
     * Sign [input] using [identity], writing the result to [output].
     * Uses APK Signature Scheme v2 and v3 only (no v1/JAR signing).
     *
     * apksig preserves alignment when signing. The output APK should pass
     * `zipalign -c -P 16 -v 4` if the input was already aligned.
     *
     * @throws Exception if signing fails
     */
    fun sign(input: File, output: File, identity: SigningIdentity) {
        val signerConfig = ApkSigner.SignerConfig.Builder(
            "pikacord",
            identity.privateKey,
            listOf(identity.x509Certificate),
        ).build()

        val signer = ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(input)
            .setOutputApk(output)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()

        signer.sign()
    }

    /**
     * Sign [input] and return a new [File] with the given name suffix.
     * The signed output is written to the same directory as [input] with
     * a `-signed.apk` suffix.
     */
    fun sign(input: File, identity: SigningIdentity): File {
        val output = File(input.parentFile, input.name.replace(".apk", "-signed.apk"))
        sign(input, output, identity)
        return output
    }
}