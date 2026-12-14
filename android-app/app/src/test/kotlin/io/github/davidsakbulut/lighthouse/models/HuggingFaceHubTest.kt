package io.github.davidsakbulut.lighthouse.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HuggingFaceHubTest {

    @Test
    fun `search keeps public repos with their licence`() {
        val body = """
            [
              {"id":"Qwen/Qwen2.5-0.5B-Instruct-GGUF","likes":171,"downloads":782131,"private":false,
               "tags":["gguf","license:apache-2.0"]},
              {"id":"someone/private-GGUF","private":true,"downloads":5},
              {"modelId":"bartowski/x-GGUF","downloads":3,"tags":["gguf"]},
              {"nothing":"here"}
            ]
        """.trimIndent()
        val repos = HuggingFaceHub.parseSearch(body)
        assertEquals(listOf("Qwen/Qwen2.5-0.5B-Instruct-GGUF", "bartowski/x-GGUF"), repos.map { it.id })
        assertEquals("apache-2.0", repos[0].license)
        assertEquals(782131, repos[0].downloads)
        assertEquals(null, repos[1].license)
    }

    @Test
    fun `files keep single gguf models, smallest first, and read the quant`() {
        val body = """
            {"id":"a/b","gated":false,"siblings":[
              {"rfilename":"README.md","size":10},
              {"rfilename":"model-Q8_0.gguf","size":3000},
              {"rfilename":"model-Q4_K_M.gguf","size":1000},
              {"rfilename":"mmproj-model-f16.gguf","size":500},
              {"rfilename":"big/model-Q4_K_M-00001-of-00002.gguf","size":900},
              {"rfilename":"sub/model-IQ3_XS.gguf","lfs":{"size":800}},
              {"rfilename":"model-bf16.gguf","size":9000}
            ]}
        """.trimIndent()
        val result = HuggingFaceHub.parseFiles(body, ramBytes = 10_000)
        assertFalse(result.gated)
        assertEquals(
            listOf("sub/model-IQ3_XS.gguf", "model-Q4_K_M.gguf", "model-Q8_0.gguf", "model-bf16.gguf"),
            result.files.map { it.path },
        )
        assertEquals(listOf("IQ3_XS", "Q4_K_M", "Q8_0", "BF16"), result.files.map { it.quant })
        assertEquals("model-IQ3_XS.gguf", result.files[0].name)
        // 9000 > 60% of 10000 RAM
        assertEquals(listOf(false, false, false, true), result.files.map { it.tooBig })
    }

    @Test
    fun `gated repos are reported`() {
        assertTrue(HuggingFaceHub.parseFiles("""{"gated":"manual","siblings":[]}""", 0).gated)
        assertTrue(HuggingFaceHub.parseFiles("""{"gated":true,"siblings":[]}""", 0).gated)
        assertFalse(HuggingFaceHub.parseFiles("""{"siblings":[]}""", 0).gated)
    }

    @Test
    fun `file links escape each path segment`() {
        assertEquals(
            "https://huggingface.co/a/b/resolve/main/sub%20dir/m%23odel.gguf",
            HuggingFaceHub.fileUrl("a/b", "sub dir/m#odel.gguf"),
        )
    }

    @Test
    fun `repo names cannot leave the API path`() {
        assertTrue(HuggingFaceHub.REPO.matches("Qwen/Qwen2.5-0.5B-Instruct-GGUF"))
        assertFalse(HuggingFaceHub.REPO.matches("../etc/passwd"))
        assertFalse(HuggingFaceHub.REPO.matches("a/b/c"))
        assertFalse(HuggingFaceHub.REPO.matches("a/b?x=1"))
    }
}
