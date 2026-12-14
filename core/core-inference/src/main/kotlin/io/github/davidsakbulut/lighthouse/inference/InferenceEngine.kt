package io.github.davidsakbulut.lighthouse.inference

import kotlinx.coroutines.flow.Flow

interface InferenceEngine {

    val engineId: String

    suspend fun initialize(): EngineResult

    suspend fun loadModel(config: ModelLoadConfig): ModelLoadResult

    suspend fun unloadModel(modelId: String): EngineResult

    fun generate(request: GenerationRequest): Flow<GenerationEvent>

    suspend fun cancel(requestId: String)

    suspend fun getStatus(): EngineStatus

    /** GPUs (or other accelerators) this engine can offload to on this device. */
    suspend fun accelerators(): List<Accelerator> = emptyList()

    /** Most tokens a request may use from now on (prompt + reply); applies without a reload. */
    fun setContextLength(tokens: Int) {}

    /** The loaded model's own context limit (from its training), or null when unknown. */
    suspend fun modelContextLimit(): Int? = null

    suspend fun release()
}

data class Accelerator(
    val name: String,
    val memoryBytes: Long,
)

data class ModelLoadConfig(
    val modelId: String,
    val modelPath: String,
    val contextLength: Int = 4096,
    /** 0 = CPU only, negative = all layers on the GPU when one is available. */
    val gpuLayers: Int = 0,
    val threads: Int = -1,
)

sealed interface ModelLoadResult {
    data object Success : ModelLoadResult
    data class Error(val message: String) : ModelLoadResult
}

sealed interface EngineResult {
    data object Success : EngineResult
    data class Error(val message: String) : EngineResult
}

data class GenerationRequest(
    val requestId: String,
    val modelId: String,
    val messages: List<ChatMessage>,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val maxTokens: Int = 2048,
    val stream: Boolean = true,
    val systemPrompt: String? = null,
)

data class ChatMessage(
    val role: String,
    val content: String,
)

sealed interface GenerationEvent {
    data class Started(val requestId: String) : GenerationEvent
    data class Token(val text: String) : GenerationEvent
    data class ToolCall(val name: String, val arguments: String) : GenerationEvent
    data class Completed(val usage: TokenUsage?) : GenerationEvent
    data class Failed(val code: String, val message: String) : GenerationEvent
}

data class TokenUsage(
    val promptTokens: Int,
    val completionTokens: Int,
    val totalTokens: Int,
)

data class EngineStatus(
    val engineId: String,
    val isReady: Boolean,
    val loadedModelId: String?,
    val memoryUsageBytes: Long,
    /** Where the loaded model runs, e.g. "GPU (Adreno 740, 28/28 layers)" or "CPU". */
    val accelerator: String? = null,
)
