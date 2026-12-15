package io.github.davidsakbulut.lighthouse.server.mesh

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MeshAuthTest {

    private var now = 1_000_000L
    private val auth = MeshAuth("ABCD-EFGH-JKLM-NPQR", windowMillis = 30_000, clock = { now })

    private fun check(a: MeshAuth, headers: Map<String, String>, method: String = "POST", path: String = "/v1/chat/completions") =
        a.verify(method, path) { headers[it] }

    @Test
    fun a_signed_request_is_accepted_once() {
        val headers = auth.sign("POST", "/v1/chat/completions", "alpha")
        assertTrue(check(auth, headers))
        assertFalse(check(auth, headers), "a replayed request must fail")
    }

    @Test
    fun the_secret_itself_is_never_sent() {
        val headers = auth.sign("GET", "/mesh/v1/status", "alpha")
        assertFalse(headers.values.any { it.contains("ABCD") })
    }

    @Test
    fun another_key_fails() {
        val other = MeshAuth("ZZZZ-EFGH-JKLM-NPQR", windowMillis = 30_000, clock = { now })
        assertFalse(check(auth, other.sign("POST", "/v1/chat/completions", "alpha")))
    }

    @Test
    fun another_path_or_method_fails() {
        assertFalse(check(auth, auth.sign("POST", "/v1/chat/completions", "a"), path = "/admin/v1/models/x/load"))
        assertFalse(check(auth, auth.sign("POST", "/v1/chat/completions", "a"), method = "GET"))
    }

    @Test
    fun an_old_or_future_request_fails() {
        val old = auth.sign("POST", "/v1/chat/completions", "a")
        now += 30_001
        assertFalse(check(auth, old))
        val future = auth.sign("POST", "/v1/chat/completions", "a")
        now -= 60_002
        assertFalse(check(auth, future))
    }

    @Test
    fun missing_or_garbled_headers_fail() {
        assertFalse(check(auth, emptyMap()))
        val headers = auth.sign("POST", "/v1/chat/completions", "a")
        assertFalse(check(auth, headers + (MeshHeaders.TIME to "soon")))
        assertFalse(check(auth, headers + (MeshHeaders.SIG to "00")))
    }

    @Test
    fun a_status_proof_binds_the_answer_to_the_question() {
        val proof = auth.proof("nonce-1", "cert-b", """{"id":"b"}""")
        assertTrue(auth.checkProof("nonce-1", "cert-b", """{"id":"b"}""", proof))
        assertFalse(auth.checkProof("nonce-2", "cert-b", """{"id":"b"}""", proof))
        assertFalse(auth.checkProof("nonce-1", "cert-b", """{"id":"evil"}""", proof))
        assertFalse(auth.checkProof("nonce-1", "cert-of-a-man-in-the-middle", """{"id":"b"}""", proof))
        assertFalse(auth.checkProof("nonce-1", "cert-b", """{"id":"b"}""", null))
    }
}
