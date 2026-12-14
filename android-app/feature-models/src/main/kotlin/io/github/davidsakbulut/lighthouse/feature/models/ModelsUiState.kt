package io.github.davidsakbulut.lighthouse.feature.models

data class ModelsUiState(
    /** Installed models, plus ones being downloaded or imported. */
    val onDevice: List<ModelItem> = emptyList(),
    /** Catalog models not on the phone yet. */
    val catalog: List<ModelItem> = emptyList(),
    val freeBytes: Long = 0,
    val gpu: GpuUi = GpuUi(),
    /** One-off feedback ("Download failed: …"); cleared by onDismissMessage. */
    val message: String? = null,
)

/** GPU acceleration (llama.cpp Vulkan backend). */
data class GpuUi(
    /** False until the GPU check has run. */
    val checked: Boolean = false,
    /** Usable GPUs, e.g. "Adreno (TM) 740 · 7.4 GB". Empty when the phone has no Vulkan 1.2 GPU. */
    val devices: List<String> = emptyList(),
    /** The user's choice; models use the GPU only when this is on and a GPU exists. */
    val enabled: Boolean = true,
    /** Where the loaded model runs, e.g. "GPU (Adreno (TM) 740, 24 layers)" or "CPU". */
    val loadedOn: String? = null,
)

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
    fun dismissMessage()
}
