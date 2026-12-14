package io.github.davidsakbulut.lighthouse.model

import kotlinx.serialization.Serializable

@Serializable
data class ModelDescriptor(
    val id: String,
    val name: String,
    val repository: String,
    val filename: String,
    val format: ModelFormat,
    val engineId: String,
    val quantization: String? = null,
    val fileSizeBytes: Long? = null,
    val contextLength: Int? = null,
    val license: String? = null,
    val downloaded: Boolean = false,
    val loaded: Boolean = false,
    val apiEnabled: Boolean = false,
)

enum class ModelFormat { GGUF, MLC, EXECUTORCH }

enum class ModelStatus { AVAILABLE, DOWNLOADING, INSTALLED, LOADING, LOADED, UNLOADING, ERROR }

data class ModelState(
    val descriptor: ModelDescriptor,
    val status: ModelStatus,
    val downloadProgress: Float = 0f,
    val errorMessage: String? = null,
)
