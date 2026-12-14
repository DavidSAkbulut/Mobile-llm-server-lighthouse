package io.github.davidsakbulut.lighthouse.inference.engines.llamacpp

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

    /** Layers of the loaded model that run on the GPU; 0 when it runs on the CPU. */
    external fun nativeModelGpuLayers(modelHandle: Long): Int

    /** Usable GPUs as "description\tmemoryBytes"; empty without a Vulkan 1.2 GPU. */
    external fun nativeGpuDevices(): Array<String>

    /** Context length the model was trained with (its own upper limit). */
    external fun nativeModelContextTrain(modelHandle: Long): Int

    /** True once the GPU failed to load a model; the engine then stays on the CPU. */
    external fun nativeGpuFailed(): Boolean

    interface TokenCallback {
        /** UTF-8 bytes that always end on a complete code point. Return false to stop. */
        fun onToken(utf8: ByteArray): Boolean

        fun onDone(promptTokens: Int, completionTokens: Int)

        fun onError(message: String)
    }
}
