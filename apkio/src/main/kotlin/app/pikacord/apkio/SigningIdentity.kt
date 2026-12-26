package app.pikacord.apkio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Date
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/**
 * Self-signed signing identity, no Android APIs involved.
 * RSA-2048 + X.509 (CN=Pikacord, SHA256withRSA, 10 years), persistable as PKCS12.
 */
class SigningIdentity(
    val publicKey: PublicKey,
    val privateKey: PrivateKey,
    val x509Certificate: X509Certificate,
) {
    fun toPkcs12Bytes(password: CharArray): ByteArray {
        val ks = KeyStore.getInstance(KEYSTORE_TYPE, PROVIDER)
        ks.load(null, null)
        ks.setKeyEntry(ALIAS, privateKey, password, arrayOf<Certificate>(x509Certificate))
        val out = ByteArrayOutputStream()
        ks.store(out, password)
        return out.toByteArray()
    }

    companion object {
        private const val KEYSTORE_TYPE = "PKCS12"
        private const val ALIAS = "pikacord"
        private val PROVIDER = BouncyCastleProvider()
        private const val SIG_ALG = "SHA256withRSA"
        private const val KEY_ALG = "RSA"
        private const val KEY_SIZE = 2048
        private const val TEN_YEARS_MS = 10L * 365L * 24L * 60L * 60L * 1000L

        init {
            if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
                Security.addProvider(PROVIDER)
            }
        }

        fun generate(): SigningIdentity {
            val kpg = java.security.KeyPairGenerator.getInstance(KEY_ALG, PROVIDER)
            kpg.initialize(KEY_SIZE, SecureRandom())
            val kp = kpg.generateKeyPair()

            val now = System.currentTimeMillis()
            val notBefore = Date(now - 24L * 60L * 60L * 1000L) // tolerate clock skew
            val notAfter = Date(now + TEN_YEARS_MS)
            val name = X500Name("CN=Pikacord")

            val builder = JcaX509v3CertificateBuilder(
                name,
                BigInteger(64, SecureRandom()).abs(),
                notBefore,
                notAfter,
                name,
                kp.public,
            )
            builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))

            val signer = JcaContentSignerBuilder(SIG_ALG).setProvider(PROVIDER).build(kp.private)
            val cert = JcaX509CertificateConverter().setProvider(PROVIDER).getCertificate(builder.build(signer))
            return SigningIdentity(kp.public, kp.private, cert)
        }

        fun fromPkcs12Bytes(pkcs12: ByteArray, password: CharArray): SigningIdentity {
            val ks = KeyStore.getInstance(KEYSTORE_TYPE, PROVIDER)
            ks.load(ByteArrayInputStream(pkcs12), password)
            val alias = ks.aliases().asSequence().firstOrNull { ks.isKeyEntry(it) }
                ?: throw IllegalArgumentException("PKCS12 has no key entry")
            val key = ks.getKey(alias, password) as? PrivateKey
                ?: throw IllegalArgumentException("PKCS12 entry is not a private key")
            val cert = ks.getCertificate(alias) as? X509Certificate
                ?: throw IllegalArgumentException("PKCS12 entry has no X.509 certificate")
            return SigningIdentity(cert.publicKey, key, cert)
        }
    }
}
