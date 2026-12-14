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

    /** Blocks until generation finishes; exactly one of onDone / onError is called. */
    external fun nativeGenerate(
        modelHandle: Long,
        requestId: String,
        roles: Array<String>,
        contents: Array<String>,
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
        /** UTF-8 bytes that always end on a complete code point. Return false to stop. */
        fun onToken(utf8: ByteArray): Boolean

        fun onDone(promptTokens: Int, completionTokens: Int)

        fun onError(message: String)
    }
}
