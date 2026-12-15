package io.github.davidsakbulut.lighthouse.inference

import kotlinx.coroutines.flow.Flow

interface InferenceEngine {

    val engineId: String

    suspend fun initialize(): EngineResult

    suspend fun loadModel(config: ModelLoadConfig): ModelLoadResult

    suspend fun unloadModel(modelId: String): EngineResult

    fun generate(request: GenerationRequest): Flow<GenerationEvent>

    /** One vector per input, from the loaded model. Engines without embeddings return an Error. */
    suspend fun embed(request: EmbeddingRequest): EmbeddingResult =
        EmbeddingResult.Error("unsupported_model", "The $engineId engine cannot make embeddings")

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
    /**
     * True when this GPU's support is experimental (llama.cpp's OpenCL backend, used for Adreno
     * GPUs whose driver lacks Vulkan 1.2): it can be slower than the CPU and long prompts can
     * freeze the screen while they run. Such a GPU is off until the user turns it on.
     */
    val experimental: Boolean = false,
)

data class ModelLoadConfig(
    val modelId: String,
    val modelPath: String,
    val contextLength: Int = 4096,
    /** 0 = CPU only, negative = all layers on the GPU when one is available. */
    val gpuLayers: Int = 0,
    val threads: Int = -1,
    /**
     * Smaller model files that may serve as a draft (speculative decoding), best first. The engine
     * uses the first one of the same family, and only while the model runs on the CPU.
     */
    val draftCandidates: List<String> = emptyList(),
    /** Runs part of the model on other phones of the mesh; null keeps it all on this phone. */
    val split: LayerSplit? = null,
)

/**
 * A layer split: [endpoints] are the local ends ("127.0.0.1:port") of tunnels to the phones that
 * hold layers, and [shares] the fraction of the layers each takes, in the same order. The last
 * phone also gets the output layer, so it should be the one with the most room.
 */
data class LayerSplit(val endpoints: List<String>, val shares: List<Float>) {
    init {
        require(endpoints.isNotEmpty()) { "a split needs at least one phone" }
        require(endpoints.size == shares.size) { "one share per phone" }
        require(endpoints.all { it.startsWith("127.0.0.1:") }) { "split endpoints must be local tunnel ends" }
        require(shares.all { it > 0f }) { "every phone takes some layers" }
        require(shares.sum() <= 1.0001f) { "the phones cannot take more than the whole model" }
    }

    /** The fraction of the model on other phones. */
    val remoteShare: Float get() = shares.sum().coerceAtMost(1f)
}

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
    /** Text sent to the model as is, without the chat template (/v1/completions); replaces [messages]. */
    val prompt: String? = null,
)

data class EmbeddingRequest(
    val requestId: String,
    val modelId: String,
    val inputs: List<String>,
)

sealed interface EmbeddingResult {
    /** [vectors] are L2-normalized, one per input, in input order. */
    data class Success(val vectors: List<FloatArray>, val promptTokens: Int) : EmbeddingResult
    data class Error(val code: String, val message: String) : EmbeddingResult
}

/** Scales [v] to length 1, as OpenAI returns embeddings; a zero vector stays zero. */
fun l2Normalize(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x.toDouble() * x
    val norm = kotlin.math.sqrt(sum)
    if (norm == 0.0) return v.copyOf()
    return FloatArray(v.size) { (v[it] / norm).toFloat() }
}

data class ChatMessage(
    val role: String,
    val content: String,
)

sealed interface GenerationEvent {
    data class Started(val requestId: String) : GenerationEvent
    data class Token(val text: String) : GenerationEvent
    data class ToolCall(val name: String, val arguments: String) : GenerationEvent
    /** [finishReason] overrides the one derived from usage, e.g. "stop" after a stop sequence. */
    data class Completed(val usage: TokenUsage?, val finishReason: String? = null) : GenerationEvent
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
