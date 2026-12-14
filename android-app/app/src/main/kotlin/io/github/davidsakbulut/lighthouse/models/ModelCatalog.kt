package io.github.davidsakbulut.lighthouse.models

/**
 * Curated GGUF models that run on phones. Files and sizes checked on Hugging Face (2026-12);
 * all are ungated, so they download without an account.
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
) {
    /** Same id the app gives the installed file: its name without ".gguf". */
    val id: String get() = fileName.removeSuffix(".gguf")
    val url: String get() = "https://huggingface.co/$repo/resolve/main/$fileName"
}

object ModelCatalog {
    val models = listOf(
        CatalogModel(
            repo = "Qwen/Qwen2.5-0.5B-Instruct-GGUF", fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            name = "Qwen2.5 0.5B Instruct", publisher = "Qwen", sizeBytes = 491_400_032, license = "Apache-2.0",
            description = "Start here. Fast on any phone; good for short answers and testing.", recommended = true,
        ),
        CatalogModel(
            repo = "bartowski/Llama-3.2-1B-Instruct-GGUF", fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            name = "Llama 3.2 1B Instruct", publisher = "Meta", sizeBytes = 807_694_464, license = "Llama 3.2 Community",
            description = "Small general assistant with good English.",
        ),
        CatalogModel(
            repo = "bartowski/google_gemma-3-1b-it-GGUF", fileName = "google_gemma-3-1b-it-Q4_K_M.gguf",
            name = "Gemma 3 1B", publisher = "Google", sizeBytes = 806_058_496, license = "Gemma Terms",
            description = "Compact multilingual chat model.",
        ),
        CatalogModel(
            repo = "HuggingFaceTB/SmolLM2-1.7B-Instruct-GGUF", fileName = "smollm2-1.7b-instruct-q4_k_m.gguf",
            name = "SmolLM2 1.7B Instruct", publisher = "Hugging Face", sizeBytes = 1_055_609_536, license = "Apache-2.0",
            description = "Fully open small model, English-focused.",
        ),
        CatalogModel(
            repo = "Qwen/Qwen2.5-1.5B-Instruct-GGUF", fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            name = "Qwen2.5 1.5B Instruct", publisher = "Qwen", sizeBytes = 1_117_320_736, license = "Apache-2.0",
            description = "Best quality for its size; handles code and many languages.",
        ),
        CatalogModel(
            repo = "Qwen/Qwen3-1.7B-GGUF", fileName = "Qwen3-1.7B-Q8_0.gguf",
            name = "Qwen3 1.7B", publisher = "Qwen", sizeBytes = 1_834_426_016, license = "Apache-2.0",
            description = "Thinks step by step before answering (shows <think> text).",
        ),
        CatalogModel(
            repo = "bartowski/Llama-3.2-3B-Instruct-GGUF", fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            name = "Llama 3.2 3B Instruct", publisher = "Meta", sizeBytes = 2_019_377_696, license = "Llama 3.2 Community",
            description = "Noticeably smarter; needs a phone with 6 GB RAM or more.",
        ),
        CatalogModel(
            repo = "Qwen/Qwen3-4B-GGUF", fileName = "Qwen3-4B-Q4_K_M.gguf",
            name = "Qwen3 4B", publisher = "Qwen", sizeBytes = 2_497_280_256, license = "Apache-2.0",
            description = "Strongest in this list; needs 8 GB RAM. Slower replies.",
        ),
    )

    fun byId(id: String): CatalogModel? = models.firstOrNull { it.id == id }
}
