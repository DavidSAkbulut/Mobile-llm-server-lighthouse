package io.github.davidsakbulut.lighthouse.server.mesh

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Proves membership of a mesh without ever sending its key. A request carries an HMAC over its
 * method, path, sender, time and a one-time nonce; a peer's status answer carries an HMAC over the
 * nonce it was asked with and the answer itself. A device that only listens on the Wi-Fi, or that
 * copies a phone's mDNS record, learns nothing it can replay or use to answer.
 *
 * The traffic itself runs over TLS ([MeshGateway]), which hides and protects the bodies.
 */
class MeshAuth(
    secret: String,
    private val windowMillis: Long = 30_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val key = SecretKeySpec(secret.toByteArray(), "HmacSHA256")
    private val seen = ConcurrentHashMap<String, Long>()

    /** Headers for one request from [nodeId]. */
    fun sign(method: String, path: String, nodeId: String): Map<String, String> {
        val time = clock().toString()
        val nonce = newNonce()
        return mapOf(
            MeshHeaders.NODE to nodeId,
            MeshHeaders.TIME to time,
            MeshHeaders.NONCE to nonce,
            MeshHeaders.SIG to mac(listOf(method, path, nodeId, time, nonce)),
        )
    }

    /** True for a fresh, correctly signed request; each nonce is accepted once. */
    fun verify(method: String, path: String, header: (String) -> String?): Boolean {
        val node = header(MeshHeaders.NODE) ?: return false
        val time = header(MeshHeaders.TIME) ?: return false
        val nonce = header(MeshHeaders.NONCE)?.takeIf { it.length in 16..64 } ?: return false
        val sig = header(MeshHeaders.SIG) ?: return false
        val sent = time.toLongOrNull() ?: return false
        val now = clock()
        if (kotlin.math.abs(now - sent) > windowMillis) return false
        if (!equal(sig, mac(listOf(method, path, node, time, nonce)))) return false
        forgetOld(now)
        return seen.putIfAbsent(nonce, now) == null
    }

    /**
     * What a peer sends back with its status: binds the nonce it was asked with, the TLS
     * certificate it answered on, and the answer. A machine in the middle with its own certificate
     * cannot make one.
     */
    fun proof(nonce: String, fingerprint: String, body: String): String = mac(listOf("status", nonce, fingerprint, body))

    fun checkProof(nonce: String, fingerprint: String, body: String, proof: String?): Boolean =
        proof != null && equal(proof, proof(nonce, fingerprint, body))

    fun newNonce(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private fun mac(parts: List<String>): String {
        val m = Mac.getInstance("HmacSHA256")
        m.init(key)
        return m.doFinal(parts.joinToString("\n").toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun equal(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    /** Nonces older than the window can no longer pass the time check, so they need not be kept. */
    private fun forgetOld(now: Long) {
        if (seen.size < 512) return
        seen.entries.removeIf { now - it.value > 2 * windowMillis }
    }

    private companion object {
        val random = SecureRandom()
    }
}
