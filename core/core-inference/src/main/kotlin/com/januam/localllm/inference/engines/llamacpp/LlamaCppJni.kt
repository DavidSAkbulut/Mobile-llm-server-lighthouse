package com.januam.localllm.inference.engines.llamacpp

internal object LlamaCppJni {

    init {
        System.loadLibrary("llm_jni")
    }

    external fun nativeLoadModel(
        modelPath: String,
        contextLength: Int,
        gpuLayers: Int,
        threads: Int,
    ): Long

    external fun nativeUnloadModel(modelHandle: Long)

    external fun nativeGenerate(
        modelHandle: Long,
        requestId: String,
        prompt: String,
        contextLength: Int,
        threads: Int,
        temperature: Float,
        topP: Float,
        maxTokens: Int,
        callback: TokenCallback,
    )

    external fun nativeCancel(requestId: String)

    external fun nativeModelMemoryBytes(modelHandle: Long): Long

    interface TokenCallback {
        /** Called for each decoded token. Return false to stop generation. */
        fun onToken(token: String): Boolean

        /** Called once generation finishes. promptTokens and completionTokens are best-effort. */
        fun onDone(promptTokens: Int, completionTokens: Int)
    }
}
