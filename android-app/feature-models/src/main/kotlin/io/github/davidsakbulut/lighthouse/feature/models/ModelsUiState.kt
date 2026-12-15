package io.github.davidsakbulut.lighthouse.feature.models

data class ModelsUiState(
    /** Installed models, plus ones being downloaded or imported. */
    val onDevice: List<ModelItem> = emptyList(),
    /** Catalog models not on the phone yet. */
    val catalog: List<ModelItem> = emptyList(),
    val freeBytes: Long = 0,
    val gpu: GpuUi = GpuUi(),
    val draft: DraftUi = DraftUi(),
    val context: ContextUi = ContextUi(),
    /** Hugging Face search. */
    val hub: HubUi = HubUi(),
    /** One-off feedback ("Download failed: …"); cleared by onDismissMessage. */
    val message: String? = null,
)

/** Searching Hugging Face for GGUF models and picking a file from one. */
data class HubUi(
    val query: String = "",
    val searching: Boolean = false,
    /** Null before the first search. */
    val results: List<HubRepo>? = null,
    /** The repository whose files are shown, or null. */
    val openRepo: String? = null,
    val loadingFiles: Boolean = false,
    val files: List<HubFile> = emptyList(),
    /** Why the search or the file list failed, e.g. "No internet connection". */
    val error: String? = null,
)

data class HubRepo(
    /** "owner/name", e.g. "Qwen/Qwen2.5-0.5B-Instruct-GGUF". */
    val id: String,
    val downloads: Long,
    val likes: Long,
    val license: String?,
)

data class HubFile(
    /** Path inside the repository, e.g. "qwen2.5-0.5b-instruct-q4_k_m.gguf". */
    val path: String,
    val sizeBytes: Long,
    /** e.g. "Q4_K_M"; null when the name does not say. */
    val quant: String?,
    /** Bigger than this phone can comfortably hold in RAM. */
    val tooBig: Boolean,
    val status: ModelItem.Status = ModelItem.Status.Available,
    /** 0..1 while downloading. */
    val progress: Float? = null,
) {
    val name: String get() = path.substringAfterLast('/')
}

/** GPU acceleration (llama.cpp Vulkan backend). */
data class GpuUi(
    /** False until the GPU check has run. */
    val checked: Boolean = false,
    /** Usable GPUs, e.g. "Adreno (TM) 740 · 7.4 GB". Empty when the phone has no usable GPU. */
    val devices: List<String> = emptyList(),
    /** The user's choice; models use the GPU only when this is on and a GPU exists. */
    val enabled: Boolean = true,
    /** True when the GPU runs through OpenCL (experimental, off by default). */
    val experimental: Boolean = false,
    /** Where the loaded model runs, e.g. "GPU (Adreno (TM) 740, 24 layers)" or "CPU". */
    val loadedOn: String? = null,
)

/** Speculative decoding: a smaller model of the same family guesses tokens for the loaded one. */
data class DraftUi(
    /** The user's choice; a draft is used only when a suitable one is installed. */
    val enabled: Boolean = true,
)

/** Context window: how many tokens (prompt + reply) one request may use. */
data class ContextUi(
    /** The user's choice in tokens; 0 = automatic (from the phone's RAM). */
    val setting: Int = 0,
    /** What automatic picks on this phone. */
    val autoTokens: Int = 8_192,
    /** The loaded model's own limit, or null when no model is loaded. */
    val modelMax: Int? = null,
) {
    val chosen: Int get() = if (setting > 0) setting else autoTokens
    /** What requests really get: the choice, capped by the model. */
    val effective: Int get() = modelMax?.let { minOf(chosen, it) } ?: chosen

    companion object {
        const val MIN = 512
        const val MAX = 131_072
    }
}

data class ModelItem(
    val id: String,
    val name: String,
    /** e.g. "Qwen · Apache-2.0" or the file name for imported models. */
    val subtitle: String,
    val sizeBytes: Long,
    val description: String? = null,
    val recommended: Boolean = false,
    val status: Status,
    /** 0..1 while downloading/importing; null when the total size is unknown. */
    val progress: Float? = null,
) {
    enum class Status { Available, Downloading, Installed, Loading, Loaded }
}

/** Everything the Models screen can ask for; implemented by the app's ModelManager. */
interface ModelsActions {
    fun requestDownload(id: String)
    fun requestDownloadUrl(url: String)
    fun cancelDownload(id: String)
    fun requestLoad(id: String)
    fun requestUnload(id: String)
    fun requestDelete(id: String)
    fun setGpuEnabled(enabled: Boolean)
    fun setDraftEnabled(enabled: Boolean)
    /** Tokens per request; 0 = automatic. Values outside ContextUi.MIN..MAX are refused. */
    fun setContextLength(tokens: Int)
    fun dismissMessage()

    /** Searches Hugging Face for GGUF repositories matching [query]. */
    fun searchHub(query: String)
    /** Shows the GGUF files of [repo]; null closes the list. */
    fun openHubRepo(repo: String?)
    fun downloadHubFile(repo: String, file: HubFile)
}
