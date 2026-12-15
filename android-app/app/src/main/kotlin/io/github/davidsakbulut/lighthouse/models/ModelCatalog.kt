package io.github.davidsakbulut.lighthouse.models

/**
 * Curated GGUF models that run on phones. Files and sizes checked on Hugging Face (2026-12);
 * all are ungated, so they download without an account.
 *
 * Q4_0 where the model has it: llama.cpp repacks Q4_0 for the phone's CPU at load, which reads
 * prompts about 2.7x faster than Q4_K_M (measured with Qwen2.5 0.5B on a Snapdragon 7s Gen 2)
 * at a small cost in quality.
 */
data class CatalogModel(
    val repo: String,
    val fileName: String,
    val name: String,
    val publisher: String,
    val sizeBytes: Long,
    val license: String,
    val description: String,
    val recommended: Boolean = false,
    /** Ids of files this entry offered before (e.g. its Q4_K_M), still shown under its name. */
    val legacyIds: List<String> = emptyList(),
) {
    /** Same id the app gives the installed file: its name without ".gguf". */
    val id: String get() = fileName.removeSuffix(".gguf")
    val url: String get() = "https://huggingface.co/$repo/resolve/main/$fileName"
}

object ModelCatalog {
    val models = listOf(
        CatalogModel(
            repo = "Qwen/Qwen2.5-0.5B-Instruct-GGUF", fileName = "qwen2.5-0.5b-instruct-q4_0.gguf",
            name = "Qwen2.5 0.5B Instruct", publisher = "Qwen", sizeBytes = 428_730_208, license = "Apache-2.0",
            description = "Start here. Fast on any phone; good for short answers and testing.", recommended = true,
            legacyIds = listOf("qwen2.5-0.5b-instruct-q4_k_m"),
        ),
        CatalogModel(
            repo = "bartowski/Llama-3.2-1B-Instruct-GGUF", fileName = "Llama-3.2-1B-Instruct-Q4_0.gguf",
            name = "Llama 3.2 1B Instruct", publisher = "Meta", sizeBytes = 773_025_920, license = "Llama 3.2 Community",
            description = "Small general assistant with good English.",
            legacyIds = listOf("Llama-3.2-1B-Instruct-Q4_K_M"),
        ),
        CatalogModel(
            repo = "bartowski/google_gemma-3-1b-it-GGUF", fileName = "google_gemma-3-1b-it-Q4_0.gguf",
            name = "Gemma 3 1B", publisher = "Google", sizeBytes = 721_918_720, license = "Gemma Terms",
            description = "Compact multilingual chat model.",
            legacyIds = listOf("google_gemma-3-1b-it-Q4_K_M"),
        ),
        CatalogModel(
            repo = "bartowski/SmolLM2-1.7B-Instruct-GGUF", fileName = "SmolLM2-1.7B-Instruct-Q4_0.gguf",
            name = "SmolLM2 1.7B Instruct", publisher = "Hugging Face", sizeBytes = 993_874_912, license = "Apache-2.0",
            description = "Fully open small model, English-focused.",
            legacyIds = listOf("smollm2-1.7b-instruct-q4_k_m"),
        ),
        CatalogModel(
            repo = "Qwen/Qwen2.5-1.5B-Instruct-GGUF", fileName = "qwen2.5-1.5b-instruct-q4_0.gguf",
            name = "Qwen2.5 1.5B Instruct", publisher = "Qwen", sizeBytes = 1_066_227_232, license = "Apache-2.0",
            description = "Best quality for its size; handles code and many languages.",
            legacyIds = listOf("qwen2.5-1.5b-instruct-q4_k_m"),
        ),
        CatalogModel(
            repo = "Qwen/Qwen3-1.7B-GGUF", fileName = "Qwen3-1.7B-Q8_0.gguf",
            name = "Qwen3 1.7B", publisher = "Qwen", sizeBytes = 1_834_426_016, license = "Apache-2.0",
            description = "Thinks step by step before answering (shows <think> text).",
        ),
        CatalogModel(
            repo = "bartowski/Llama-3.2-3B-Instruct-GGUF", fileName = "Llama-3.2-3B-Instruct-Q4_0.gguf",
            name = "Llama 3.2 3B Instruct", publisher = "Meta", sizeBytes = 1_921_909_280, license = "Llama 3.2 Community",
            description = "Noticeably smarter; needs a phone with 6 GB RAM or more.",
            legacyIds = listOf("Llama-3.2-3B-Instruct-Q4_K_M"),
        ),
        CatalogModel(
            repo = "unsloth/Qwen3-4B-GGUF", fileName = "Qwen3-4B-Q4_0.gguf",
            name = "Qwen3 4B", publisher = "Qwen", sizeBytes = 2_375_773_472, license = "Apache-2.0",
            description = "Strongest in this list; needs 8 GB RAM. Slower replies.",
            legacyIds = listOf("Qwen3-4B-Q4_K_M"),
        ),
    )

    /** The entry for a file id, including files an entry offered before. */
    fun byId(id: String): CatalogModel? = models.firstOrNull { it.id == id || id in it.legacyIds }
}
