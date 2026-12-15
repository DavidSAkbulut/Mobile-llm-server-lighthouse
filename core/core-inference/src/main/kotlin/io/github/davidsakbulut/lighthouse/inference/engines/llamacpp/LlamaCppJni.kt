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

    /** Loads with [remoteShare] of the layers on the phones behind [endpoints] ("127.0.0.1:port" tunnel ends). */
    external fun nativeLoadModelSplit(modelPath: String, endpoints: Array<String>, remoteShare: Float): Long

    external fun nativeModelRemoteLayers(modelHandle: Long): Int

    /** Serves this phone's CPU to another phone's split model; never returns. */
    external fun nativeServeLayers(endpoint: String, threads: Int)

    /** True when the model file at [draftPath] can guess tokens for the loaded model (same vocabulary). */
    external fun nativeDraftCompatible(modelHandle: Long, draftPath: String): Boolean

    /** Blocks until generation finishes; exactly one of onDone / onError is called. */
    external fun nativeGenerate(
        modelHandle: Long,
        /** A loaded model of the same family that guesses tokens ahead; 0 for none. */
        draftHandle: Long,
        requestId: String,
        roles: Array<String>,
        contents: Array<String>,
        /** Used as is when not null; roles/contents are then ignored. */
        rawPrompt: String?,
        contextLength: Int,
        threads: Int,
        temperature: Float,
        topP: Float,
        maxTokens: Int,
        callback: TokenCallback,
    )

    /**
     * One pooled, unnormalized embedding per text; tokenCountOut[0] gets the tokens read.
     * Throws IllegalStateException("code:message") on failure.
     */
    external fun nativeEmbed(
        modelHandle: Long,
        /** nativeCancel(requestId) stops it before the next input. */
        requestId: String,
        texts: Array<String>,
        contextLength: Int,
        threads: Int,
        tokenCountOut: IntArray,
    ): Array<FloatArray>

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

    /** Instruction sets of the CPU code picked for this phone ("DOTPROD FP16_VA ..."); empty for plain ARMv8. */
    external fun nativeCpuFeatures(): String

    interface TokenCallback {
        /** UTF-8 bytes that always end on a complete code point. Return false to stop. */
        fun onToken(utf8: ByteArray): Boolean

        fun onDone(promptTokens: Int, completionTokens: Int)

        fun onError(message: String)
    }
}
