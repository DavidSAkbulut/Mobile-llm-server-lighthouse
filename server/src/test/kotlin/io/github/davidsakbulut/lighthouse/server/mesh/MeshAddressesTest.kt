package io.github.davidsakbulut.lighthouse.server.mesh

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MeshAddressesTest {
    @Test
    fun private_lan_addresses_are_allowed() {
        listOf("https://192.168.1.7:8081", "https://172.27.177.21:8091", "https://10.0.0.2:8081", "https://127.0.0.1:9000/")
            .forEach { assertTrue(MeshAddresses.isAllowed(it), it) }
    }

    @Test
    fun public_names_and_other_schemes_are_refused() {
        listOf(
            "https://8.8.8.8:8081", "http://192.168.1.7:8080", "https://evil.example:8081", "https://192.168.1.7",
            "https://192.168.1.7:8081/v1", "ftp://10.0.0.1:21", "not a url", "https://172.32.0.1:8081",
        ).forEach { assertFalse(MeshAddresses.isAllowed(it), it) }
    }
}
