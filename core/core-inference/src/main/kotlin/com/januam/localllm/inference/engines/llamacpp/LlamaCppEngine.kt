package com.januam.localllm.inference.engines.llamacpp

import com.januam.localllm.inference.EngineResult
import com.januam.localllm.inference.EngineStatus
import com.januam.localllm.inference.GenerationEvent
import com.januam.localllm.inference.GenerationRequest
import com.januam.localllm.inference.InferenceEngine
import com.januam.localllm.inference.ModelLoadConfig
import com.januam.localllm.inference.ModelLoadResult
import com.januam.localllm.inference.TokenUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

class LlamaCppEngine : InferenceEngine {

    override val engineId: String = "llama_cpp"

    @Volatile private var modelHandle: Long = 0L
    @Volatile private var loadedConfig: ModelLoadConfig? = null

    override suspend fun initialize(): EngineResult = EngineResult.Success

    override suspend fun loadModel(config: ModelLoadConfig): ModelLoadResult = withContext(Dispatchers.IO) {
        releaseHandle()
        val handle = LlamaCppJni.nativeLoadModel(
            modelPath = config.modelPath,
            contextLength = config.contextLength,
            gpuLayers = config.gpuLayers,
            threads = config.threads,
        )
        if (handle == 0L) return@withContext ModelLoadResult.Error("Failed to load ${config.modelPath}")
        modelHandle = handle
        loadedConfig = config
        ModelLoadResult.Success
    }

    override suspend fun unloadModel(modelId: String): EngineResult = withContext(Dispatchers.IO) {
        if (loadedConfig?.modelId != modelId) return@withContext EngineResult.Error("Model $modelId is not loaded")
        releaseHandle()
        EngineResult.Success
    }

    override fun generate(request: GenerationRequest): Flow<GenerationEvent> = callbackFlow {
        val handle = modelHandle
        val config = loadedConfig
        if (handle == 0L || config == null || config.modelId != request.modelId) {
            send(GenerationEvent.Failed("model_not_loaded", "Model ${request.modelId} is not loaded"))
            close()
            return@callbackFlow
        }

        send(GenerationEvent.Started(request.requestId))

        val messages = buildList {
            request.systemPrompt?.takeIf { it.isNotBlank() }?.let { add("system" to it) }
            request.messages.forEach { add(it.role to it.content) }
        }

        LlamaCppJni.nativeGenerate(
            modelHandle = handle,
            requestId = request.requestId,
            roles = messages.map { it.first }.toTypedArray(),
            contents = messages.map { it.second }.toTypedArray(),
            contextLength = config.contextLength,
            threads = config.threads,
            temperature = request.temperature,
            topP = request.topP,
            maxTokens = request.maxTokens,
            callback = object : LlamaCppJni.TokenCallback {
                // Runs on the native generation thread, so blocking here applies backpressure
                // instead of dropping tokens when the collector is slow.
                override fun onToken(utf8: ByteArray): Boolean =
                    trySendBlocking(GenerationEvent.Token(utf8.decodeToString())).isSuccess

                override fun onDone(promptTokens: Int, completionTokens: Int) {
                    trySendBlocking(
                        GenerationEvent.Completed(TokenUsage(promptTokens, completionTokens, promptTokens + completionTokens))
                    )
                    close()
                }

                override fun onError(message: String) {
                    trySendBlocking(GenerationEvent.Failed("engine_error", message))
                    close()
                }
            },
        )

        awaitClose { LlamaCppJni.nativeCancel(request.requestId) }
    }.flowOn(Dispatchers.IO)

    override suspend fun cancel(requestId: String) {
        LlamaCppJni.nativeCancel(requestId)
    }

    override suspend fun getStatus(): EngineStatus {
        val handle = modelHandle
        return EngineStatus(
            engineId = engineId,
            isReady = handle != 0L,
            loadedModelId = loadedConfig?.modelId,
            memoryUsageBytes = if (handle != 0L) LlamaCppJni.nativeModelMemoryBytes(handle) else 0L,
        )
    }

    override suspend fun release() = withContext(Dispatchers.IO) { releaseHandle() }

    private fun releaseHandle() {
        val handle = modelHandle
        modelHandle = 0L
        loadedConfig = null
        if (handle != 0L) LlamaCppJni.nativeUnloadModel(handle)
    }
}
