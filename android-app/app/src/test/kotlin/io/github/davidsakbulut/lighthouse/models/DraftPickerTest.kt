package io.github.davidsakbulut.lighthouse.models

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DraftPickerTest {
    private val dir = Files.createTempDirectory("drafts").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun model(name: String, mb: Int): File =
        File(dir, "$name.gguf").apply { writeBytes(ByteArray(mb * 1024)) } // KB stand in for MB

    private val ram = 8L * 1024 * 1024 // 8 "GB" in the same scale

    @Test
    fun `smaller models come first and the main model is never its own draft`() {
        val main = model("qwen-3b", 2000)
        val tiny = model("qwen-0.5b", 430)
        val small = model("llama-1b", 490)
        assertEquals(listOf(tiny, small), draftCandidates(main, listOf(main, small, tiny), ram))
    }

    @Test
    fun `a draft more than a quarter of the main model's size is left out`() {
        // Qwen2.5 0.5B beside Qwen2.5 1.5B: measured slower than no draft at all.
        val main = model("qwen-1.5b", 1066)
        val draft = model("qwen-0.5b", 429)
        assertEquals(emptyList(), draftCandidates(main, listOf(main, draft), ram))
    }

    @Test
    fun `a draft that does not fit in memory beside the main model is left out`() {
        val main = model("qwen-7b", 4000)
        val tiny = model("qwen-1.5b", 1000)
        assertEquals(emptyList(), draftCandidates(main, listOf(main, tiny), ramBytes = 8L * 1024 * 1000 / 2))
    }
}
