package com.januam.localllm.inference.engines.llamacpp

import com.januam.localllm.inference.ChatMessage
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

class LlamaCppEngine : InferenceEngine {

    override val engineId: String = "llama_cpp"

    private val modelHandle = AtomicLong(0L)
    private var loadedModelId: String? = null
    private var loadedConfig: ModelLoadConfig? = null

    override suspend fun initialize(): EngineResult = EngineResult.Success

    override suspend fun loadModel(config: ModelLoadConfig): ModelLoadResult =
        withContext(Dispatchers.IO) {
            if (modelHandle.get() != 0L) {
                LlamaCppJni.nativeUnloadModel(modelHandle.getAndSet(0L))
                loadedModelId = null
            }
            val handle = LlamaCppJni.nativeLoadModel(
                modelPath     = config.modelPath,
                contextLength = config.contextLength,
                gpuLayers     = config.gpuLayers,
                threads       = config.threads,
            )
            if (handle == 0L) return@withContext ModelLoadResult.Error("llama_model_load_from_file returned null")
            modelHandle.set(handle)
            loadedModelId = config.modelId
            loadedConfig = config
            ModelLoadResult.Success
        }

    override suspend fun unloadModel(modelId: String): EngineResult =
        withContext(Dispatchers.IO) {
            if (loadedModelId != modelId) return@withContext EngineResult.Error("Model $modelId not loaded")
            val handle = modelHandle.getAndSet(0L)
            if (handle != 0L) LlamaCppJni.nativeUnloadModel(handle)
            loadedModelId = null
            loadedConfig = null
            EngineResult.Success
        }

    override fun generate(request: GenerationRequest): Flow<GenerationEvent> = callbackFlow {
        val handle = modelHandle.get()
        if (handle == 0L) {
            send(GenerationEvent.Failed("ENGINE_NOT_READY", "No model loaded"))
            close()
            return@callbackFlow
        }

        send(GenerationEvent.Started(request.requestId))

        val config = loadedConfig!!
        val prompt  = buildPrompt(request.messages, request.systemPrompt)

        LlamaCppJni.nativeGenerate(
            modelHandle   = handle,
            requestId     = request.requestId,
            prompt        = prompt,
            contextLength = config.contextLength,
            threads       = config.threads,
            temperature   = request.temperature,
            topP          = request.topP,
            maxTokens     = request.maxTokens,
            callback      = object : LlamaCppJni.TokenCallback {
                override fun onToken(token: String): Boolean {
                    if (channel.isClosedForSend) return false
                    trySend(GenerationEvent.Token(token))
                    return true
                }
                override fun onDone(promptTokens: Int, completionTokens: Int) {
                    trySend(GenerationEvent.Completed(
                        TokenUsage(promptTokens, completionTokens, promptTokens + completionTokens)
                    ))
                    close()
                }
            }
        )

        awaitClose { LlamaCppJni.nativeCancel(request.requestId) }
    }.flowOn(Dispatchers.IO)

    override suspend fun cancel(requestId: String) {
        LlamaCppJni.nativeCancel(requestId)
    }

    override suspend fun getStatus(): EngineStatus {
        val handle = modelHandle.get()
        val memBytes = if (handle != 0L) LlamaCppJni.nativeModelMemoryBytes(handle) else 0L
        return EngineStatus(
            engineId       = engineId,
            isReady        = handle != 0L,
            loadedModelId  = loadedModelId,
            memoryUsageBytes = memBytes,
        )
    }

    override suspend fun release() {
        val handle = modelHandle.getAndSet(0L)
        if (handle != 0L) {
            withContext(Dispatchers.IO) { LlamaCppJni.nativeUnloadModel(handle) }
        }
        loadedModelId = null
        loadedConfig  = null
    }

    // ─── Prompt formatting ───────────────────────────────────────────────────

    private fun buildPrompt(messages: List<ChatMessage>, systemPrompt: String?): String {
        val sb = StringBuilder()
        if (!systemPrompt.isNullOrBlank()) {
            sb.append("<|system|>\n").append(systemPrompt).append("\n")
        }
        for (msg in messages) {
            when (msg.role) {
                "user"      -> sb.append("<|user|>\n").append(msg.content).append("\n")
                "assistant" -> sb.append("<|assistant|>\n").append(msg.content).append("\n")
                "system"    -> sb.append("<|system|>\n").append(msg.content).append("\n")
            }
        }
        sb.append("<|assistant|>\n")
        return sb.toString()
    }
}
