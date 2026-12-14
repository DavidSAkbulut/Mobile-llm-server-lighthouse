package io.github.davidsakbulut.lighthouse.server

import io.github.davidsakbulut.lighthouse.network.ServerPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServerPortTest {
    @Test
    fun `accepts ports from 1024 to 65535`() {
        assertEquals(8080, ServerPort.parse("8080"))
        assertEquals(1024, ServerPort.parse(" 1024 "))
        assertEquals(65535, ServerPort.parse("65535"))
    }

    @Test
    fun `rejects privileged, too large and non-numeric ports`() {
        listOf("", "80", "1023", "65536", "99999", "123456", "80a", "-8080", "8 080", "+8080").forEach {
            assertNull(ServerPort.parse(it), "\"$it\" should be rejected")
        }
    }
}

class ServerStartTest {
    @Test
    fun `start reports a taken port instead of failing in the background`() {
        java.net.ServerSocket(0).use { taken ->
            val server = LighthouseServer(
                ServerConfig(port = taken.localPort, mdnsName = null),
                ServerDependencies(
                    scheduler = io.github.davidsakbulut.lighthouse.scheduler.DefaultInferenceScheduler(resolveEngine = { null }),
                    models = object : io.github.davidsakbulut.lighthouse.model.ModelRepository {
                        override suspend fun listModels() = emptyList<io.github.davidsakbulut.lighthouse.model.ModelDescriptor>()
                        override suspend fun getModel(id: String) = null
                    },
                    engineStatus = { emptyList() },
                ),
            )
            kotlin.test.assertFailsWith<java.net.BindException> { server.start() }
        }
    }
}
