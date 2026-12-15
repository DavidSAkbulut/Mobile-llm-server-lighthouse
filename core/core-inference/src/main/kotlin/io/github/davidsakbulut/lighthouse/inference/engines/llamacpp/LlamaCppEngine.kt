package io.github.davidsakbulut.lighthouse.inference.engines.llamacpp

import io.github.davidsakbulut.lighthouse.inference.Accelerator
import io.github.davidsakbulut.lighthouse.inference.EmbeddingRequest
import io.github.davidsakbulut.lighthouse.inference.EmbeddingResult
import io.github.davidsakbulut.lighthouse.inference.EngineResult
import io.github.davidsakbulut.lighthouse.inference.EngineStatus
import io.github.davidsakbulut.lighthouse.inference.GenerationEvent
import io.github.davidsakbulut.lighthouse.inference.GenerationRequest
import io.github.davidsakbulut.lighthouse.inference.InferenceEngine
import io.github.davidsakbulut.lighthouse.inference.ModelLoadConfig
import io.github.davidsakbulut.lighthouse.inference.ModelLoadResult
import io.github.davidsakbulut.lighthouse.inference.TokenUsage
import io.github.davidsakbulut.lighthouse.inference.l2Normalize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

class LlamaCppEngine : InferenceEngine {

    override val engineId: String = "llama_cpp"

    @Volatile private var modelHandle: Long = 0L
    /** The draft model beside the main one (speculative decoding); 0 when none fits. */
    @Volatile private var draftHandle: Long = 0L
    @Volatile private var loadedConfig: ModelLoadConfig? = null
    /** Read once at load: status polls must never wait on the model lock during a long load. */
    @Volatile private var loadedBytes: Long = 0L

    /** The loaded model's id, or null; readable from any thread without waiting. */
    val loadedModelId: String? get() = loadedConfig?.modelId

    /** Memory the loaded model (and its draft) holds, 0 when none is loaded. */
    val loadedMemoryBytes: Long get() = if (loadedConfig != null) loadedBytes else 0L
    @Volatile private var loadedAccelerator: String? = null
    @Volatile private var contextTokens: Int = 4096
    private val gpus: List<Accelerator> by lazy {
        LlamaCppJni.nativeGpuDevices().mapNotNull { entry ->
            val parts = entry.split('\t')
            parts.getOrNull(0)?.let {
                Accelerator(it, parts.getOrNull(1)?.toLongOrNull() ?: 0L, experimental = parts.getOrNull(2) == "OpenCL")
            }
        }
    }

    /**
     * Generations hold the read lock for as long as native code uses the model; load/unload take
     * the write lock, so a model is never freed under a running generation (use-after-free).
     */
    private val modelLock = ReentrantReadWriteLock()
    private val activeRequests = ConcurrentHashMap.newKeySet<String>()

    override suspend fun initialize(): EngineResult = EngineResult.Success

    override suspend fun loadModel(config: ModelLoadConfig): ModelLoadResult = withContext(Dispatchers.IO) {
        cancelActive()
        modelLock.write {
            releaseHandleLocked()
            val split = config.split
            val handle = if (split != null) {
                LlamaCppJni.nativeLoadModelSplit(config.modelPath, split.endpoints.toTypedArray(), split.shares.toFloatArray())
            } else {
                LlamaCppJni.nativeLoadModel(
                    modelPath = config.modelPath,
                    contextLength = config.contextLength,
                    gpuLayers = config.gpuLayers,
                    threads = config.threads,
                )
            }
            if (handle == 0L) return@withContext ModelLoadResult.Error("Failed to load ${config.modelPath}")
            modelHandle = handle
            loadedBytes = LlamaCppJni.nativeModelMemoryBytes(handle)
            val gpuLayers = LlamaCppJni.nativeModelGpuLayers(handle)
            val remoteLayers = LlamaCppJni.nativeModelRemoteLayers(handle)
            val draftPath = if (gpuLayers == 0 && split == null) loadDraftLocked(handle, config) else null
            loadedAccelerator = when {
                split != null -> "CPU + ${split.endpoints.size} mesh phone(s), $remoteLayers layers there"
                gpuLayers > 0 -> "GPU (${gpus.firstOrNull()?.name ?: "Vulkan"}, $gpuLayers layers)"
                config.gpuLayers != 0 && LlamaCppJni.nativeGpuFailed() -> "CPU (the GPU could not start on this device)"
                else -> cpuLabel(LlamaCppJni.nativeCpuFeatures())
            } + (draftPath?.let { ", draft ${java.io.File(it).nameWithoutExtension}" } ?: "")
            loadedConfig = config
            contextTokens = config.contextLength
        }
        ModelLoadResult.Success
    }

    override suspend fun unloadModel(modelId: String): EngineResult = withContext(Dispatchers.IO) {
        if (loadedConfig?.modelId != modelId) return@withContext EngineResult.Error("Model $modelId is not loaded")
        cancelActive()
        modelLock.write { releaseHandleLocked() }
        EngineResult.Success
    }

    override fun generate(request: GenerationRequest): Flow<GenerationEvent> = callbackFlow {
        val messages = buildList {
            request.systemPrompt?.takeIf { it.isNotBlank() }?.let { add("system" to it) }
            request.messages.forEach { add(it.role to it.content) }
        }

        // nativeGenerate blocks this IO thread, so the read lock is taken and released on one thread.
        modelLock.read {
            val handle = modelHandle
            val config = loadedConfig
            if (handle == 0L || config == null || config.modelId != request.modelId) {
                trySend(GenerationEvent.Failed("model_not_loaded", "Model ${request.modelId} is not loaded"))
                close()
                return@read
            }
            trySend(GenerationEvent.Started(request.requestId))
            activeRequests += request.requestId
            try {
                LlamaCppJni.nativeGenerate(
                    modelHandle = handle,
                    draftHandle = draftHandle,
                    requestId = request.requestId,
                    roles = messages.map { it.first }.toTypedArray(),
                    contents = messages.map { it.second }.toTypedArray(),
                    rawPrompt = request.prompt,
                    contextLength = contextTokens,
                    threads = config.threads,
                    temperature = request.temperature,
                    topP = request.topP,
                    maxTokens = request.maxTokens,
                    callback = object : LlamaCppJni.TokenCallback {
                        // Blocking here applies backpressure instead of dropping tokens; it fails
                        // (→ stop) once the collector is gone.
                        override fun onToken(utf8: ByteArray): Boolean =
                            trySendBlocking(GenerationEvent.Token(utf8.decodeToString())).isSuccess

                        override fun onDone(promptTokens: Int, completionTokens: Int) {
                            trySendBlocking(
                                GenerationEvent.Completed(TokenUsage(promptTokens, completionTokens, promptTokens + completionTokens))
                            )
                            close()
                        }

                        override fun onError(message: String) {
                            val code = message.substringBefore(':', "").takeIf { it == CONTEXT_LENGTH_EXCEEDED || it == "cancelled" }
                            trySendBlocking(GenerationEvent.Failed(code ?: "engine_error", if (code != null) message.substringAfter(':') else message))
                            close()
                        }
                    },
                )
            } finally {
                activeRequests -= request.requestId
            }
        }
        close()
        awaitClose { LlamaCppJni.nativeCancel(request.requestId) }
    }.flowOn(Dispatchers.IO)

    override suspend fun embed(request: EmbeddingRequest): EmbeddingResult = coroutineScope {
        // nativeEmbed blocks; when the caller goes away (client disconnected), stop it between inputs
        // so it does not hold the model and the scheduler's only slot for minutes.
        val cancelHook = launch {
            try {
                awaitCancellation()
            } finally {
                LlamaCppJni.nativeCancel(request.requestId)
            }
        }
        try {
            embedBlocking(request)
        } finally {
            cancelHook.cancel()
        }
    }

    private suspend fun embedBlocking(request: EmbeddingRequest): EmbeddingResult = withContext(Dispatchers.IO) {
        modelLock.read {
            val handle = modelHandle
            val config = loadedConfig
            if (handle == 0L || config == null || config.modelId != request.modelId) {
                return@read EmbeddingResult.Error("model_not_loaded", "Model ${request.modelId} is not loaded")
            }
            val tokens = IntArray(1)
            activeRequests += request.requestId
            try {
                val vectors = LlamaCppJni.nativeEmbed(handle, request.requestId, request.inputs.toTypedArray(), contextTokens, config.threads, tokens)
                EmbeddingResult.Success(vectors.map(::l2Normalize), tokens[0])
            } catch (e: IllegalStateException) {
                val message = e.message.orEmpty()
                EmbeddingResult.Error(message.substringBefore(':', "engine_error"), message.substringAfter(':'))
            } finally {
                activeRequests -= request.requestId
            }
        }
    }

    override suspend fun cancel(requestId: String) {
        if (modelHandle != 0L) LlamaCppJni.nativeCancel(requestId)
    }

    override suspend fun getStatus(): EngineStatus {
        val config = loadedConfig
        return EngineStatus(
            engineId = engineId,
            isReady = config != null,
            loadedModelId = config?.modelId,
            memoryUsageBytes = if (config != null) loadedBytes else 0L,
            accelerator = if (config != null) loadedAccelerator else null,
        )
    }

    override suspend fun accelerators(): List<Accelerator> = withContext(Dispatchers.IO) { gpus }

    override fun setContextLength(tokens: Int) {
        contextTokens = tokens
    }

    override suspend fun modelContextLimit(): Int? = withContext(Dispatchers.IO) {
        modelLock.read { modelHandle.takeIf { it != 0L }?.let { LlamaCppJni.nativeModelContextTrain(it) }?.takeIf { it > 0 } }
    }

    override suspend fun release() = withContext(Dispatchers.IO) {
        cancelActive()
        modelLock.write { releaseHandleLocked() }
    }

    private fun cancelActive() {
        activeRequests.toList().forEach { LlamaCppJni.nativeCancel(it) }
    }

    /** Loads the first candidate of the main model's family as its draft; returns its path. */
    private fun loadDraftLocked(handle: Long, config: ModelLoadConfig): String? {
        val path = config.draftCandidates.firstOrNull { LlamaCppJni.nativeDraftCompatible(handle, it) } ?: return null
        val draft = LlamaCppJni.nativeLoadModel(path, config.contextLength, gpuLayers = 0, threads = config.threads)
        if (draft == 0L) return null
        draftHandle = draft
        loadedBytes += LlamaCppJni.nativeModelMemoryBytes(draft)
        return path
    }

    private fun releaseHandleLocked() {
        val draft = draftHandle
        draftHandle = 0L
        if (draft != 0L) LlamaCppJni.nativeUnloadModel(draft)
        val handle = modelHandle
        modelHandle = 0L
        loadedConfig = null
        loadedBytes = 0L
        loadedAccelerator = null
        if (handle != 0L) LlamaCppJni.nativeUnloadModel(handle)
    }

    private companion object {
        /** Same code as OpenAI, so clients show it instead of retrying. */
        const val CONTEXT_LENGTH_EXCEEDED = "context_length_exceeded"
    }
}

/** "CPU (dotprod, i8mm)" from the ggml feature names, so the app shows which fast paths run. */
internal fun cpuLabel(features: String): String {
    val names = mapOf("DOTPROD" to "dotprod", "MATMUL_INT8" to "i8mm", "FP16_VA" to "fp16", "SVE" to "SVE", "SVE2" to "SVE2", "SME" to "SME")
    val shown = features.split(' ').mapNotNull { names[it] }
    return if (shown.isEmpty()) "CPU" else "CPU (${shown.joinToString(", ")})"
}
