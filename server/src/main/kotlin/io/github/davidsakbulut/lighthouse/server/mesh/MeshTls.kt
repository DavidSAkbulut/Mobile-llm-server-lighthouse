package io.github.davidsakbulut.lighthouse.server.mesh

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * A phone's TLS identity in the mesh: an EC key and a self-signed certificate. Nobody signs it;
 * peers trust it because its fingerprint arrives inside a status answer signed with the mesh key.
 */
class MeshIdentity private constructor(private val store: KeyStore) {

    val certificate: X509Certificate = store.getCertificate(ALIAS) as X509Certificate

    /** SHA-256 of the certificate, lowercase hex. */
    val fingerprint: String = fingerprintOf(certificate)

    internal fun keyStore(): KeyStore = store

    /** PKCS#12 bytes, for the app to keep between runs. */
    fun save(): ByteArray = ByteArrayOutputStream().also { store.store(it, PASSWORD) }.toByteArray()

    companion object {
        private const val ALIAS = "mesh"
        // The file lives in the app's private storage; PKCS#12 needs some password.
        private val PASSWORD = "lighthouse-mesh".toCharArray()
        private val random = SecureRandom()

        fun generate(commonName: String): MeshIdentity {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
            val cert = SelfSigned.certificate(pair, commonName)
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry(ALIAS, pair.private, PASSWORD, arrayOf(cert))
            }
            return MeshIdentity(store)
        }

        fun load(bytes: ByteArray): MeshIdentity =
            MeshIdentity(KeyStore.getInstance("PKCS12").apply { load(ByteArrayInputStream(bytes), PASSWORD) })

        internal fun password() = PASSWORD

        fun fingerprintOf(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
    }
}

object MeshTls {

    /** One connection's expectation: [expected] pins a fingerprint; null only records [observed]. */
    class Pin(val expected: String?) {
        @Volatile var observed: String? = null
    }

    fun serverContext(identity: MeshIdentity): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(identity.keyStore(), MeshIdentity.password())
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
    }

    /**
     * Trusts exactly the pinned certificate. With no pin it accepts any and records it: the caller
     * then trusts the connection only after the peer proved, with the mesh key, that this very
     * fingerprint is its own.
     */
    fun clientContext(pin: Pin): SSLContext {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
                throw CertificateException("the mesh does not use client certificates")

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                val leaf = chain.firstOrNull() ?: throw CertificateException("no certificate")
                val seen = MeshIdentity.fingerprintOf(leaf)
                pin.observed = seen
                if (pin.expected != null && !MessageDigest.isEqual(seen.toByteArray(), pin.expected.toByteArray())) {
                    throw CertificateException("not the certificate this peer proved")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    }
}

/** Writes a minimal X.509 v1 certificate in DER, so no certificate library is needed on Android. */
private object SelfSigned {
    private val ECDSA_SHA256 = byteArrayOf(0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x04, 0x03, 0x02)
    private val COMMON_NAME = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)
    private const val YEARS = 20

    fun certificate(pair: KeyPair, commonName: String): X509Certificate {
        val name = seq(set(seq(COMMON_NAME + tlv(0x0c, commonName.toByteArray()))))
        val now = System.currentTimeMillis()
        val serial = BigInteger(1, ByteArray(16).also(SecureRandom()::nextBytes)).toByteArray()
        val algorithm = seq(ECDSA_SHA256)
        val tbs = seq(
            tlv(0x02, serial),
            algorithm,
            name,
            seq(time(now - 24 * 3600_000L) + time(now + YEARS * 365L * 24 * 3600_000L)),
            name,
            pair.public.encoded,
        )
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(tbs)
            sign()
        }
        val der = seq(tbs, algorithm, tlv(0x03, byteArrayOf(0) + sig))
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }

    /** UTCTime before 2050, GeneralizedTime after, as RFC 5280 asks. */
    private fun time(millis: Long): ByteArray {
        val year = SimpleDateFormat("yyyy").apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis)).toInt()
        val (tag, pattern) = if (year < 2050) 0x17 to "yyMMddHHmmss'Z'" else 0x18 to "yyyyMMddHHmmss'Z'"
        val text = SimpleDateFormat(pattern).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))
        return tlv(tag, text.toByteArray())
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { acc, b -> acc + b })
    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { acc, b -> acc + b })

    private fun tlv(tag: Int, value: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + length(value.size) + value

    private fun length(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        n < 0x10000 -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        else -> byteArrayOf(0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    }
}
