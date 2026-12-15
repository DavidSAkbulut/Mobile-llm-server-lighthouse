package io.github.davidsakbulut.lighthouse.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModelCatalogTest {

    @Test
    fun `ids are unique, including older files`() {
        val all = ModelCatalog.models.flatMap { listOf(it.id) + it.legacyIds }
        assertEquals(all.size, all.toSet().size, "an id appears twice: $all")
    }

    @Test
    fun `an older Q4_K_M file keeps its catalog name`() {
        assertEquals("Qwen2.5 0.5B Instruct", ModelCatalog.byId("qwen2.5-0.5b-instruct-q4_k_m")?.name)
        assertEquals("Qwen2.5 0.5B Instruct", ModelCatalog.byId("qwen2.5-0.5b-instruct-q4_0")?.name)
    }

    @Test
    fun `small models download as Q4_0`() {
        val notQ4 = ModelCatalog.models.filterNot { it.fileName.contains("q4_0", ignoreCase = true) }.map { it.fileName }
        // Qwen3 1.7B has no Q4_0 in its own repository; its Q8_0 is fast on the CPU too.
        assertEquals(listOf("Qwen3-1.7B-Q8_0.gguf"), notQ4)
    }

    @Test
    fun `every entry is a GGUF file on Hugging Face`() {
        ModelCatalog.models.forEach {
            assertTrue(it.fileName.endsWith(".gguf"), it.fileName)
            assertTrue(it.url.startsWith("https://huggingface.co/${it.repo}/resolve/main/"), it.url)
            assertTrue(it.sizeBytes > 100_000_000, "${it.fileName} size")
        }
    }
}
