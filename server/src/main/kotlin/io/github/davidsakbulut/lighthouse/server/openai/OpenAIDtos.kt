package io.github.davidsakbulut.lighthouse.server.openai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class ChatCompletionRequest(
    val model: String,
    val messages: List<ChatMessageDto>,
    val temperature: Float? = null,
    @SerialName("top_p") val topP: Float? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    @SerialName("max_completion_tokens") val maxCompletionTokens: Int? = null,
    val stream: Boolean = false,
    @SerialName("stream_options") val streamOptions: StreamOptions? = null,
)

@Serializable
data class StreamOptions(@SerialName("include_usage") val includeUsage: Boolean = false)

/** `content` is either a string or an array of parts (`[{type:"text", text:"…"}]`). */
@Serializable
data class ChatMessageDto(val role: String, val content: JsonElement? = null) {
    fun text(): String = when (val c = content) {
        is JsonPrimitive -> c.contentOrNull.orEmpty()
        is JsonArray -> c.mapNotNull { part ->
            (part as? JsonObject)?.takeIf { it["type"]?.jsonPrimitive?.contentOrNull == "text" }
                ?.get("text")?.jsonPrimitive?.contentOrNull
        }.joinToString("\n")
        else -> ""
    }
}

@Serializable
data class AssistantMessage(val role: String = "assistant", val content: String)

@Serializable
data class Usage(
    @SerialName("prompt_tokens") val promptTokens: Int,
    @SerialName("completion_tokens") val completionTokens: Int,
    @SerialName("total_tokens") val totalTokens: Int,
)

@Serializable
data class ChatCompletionResponse(
    val id: String,
    @SerialName("object") val obj: String = "chat.completion",
    val created: Long,
    val model: String,
    val choices: List<Choice>,
    val usage: Usage? = null,
) {
    @Serializable
    data class Choice(
        val index: Int = 0,
        val message: AssistantMessage,
        @SerialName("finish_reason") val finishReason: String,
    )
}

@Serializable
data class ChatCompletionChunk(
    val id: String,
    @SerialName("object") val obj: String = "chat.completion.chunk",
    val created: Long,
    val model: String,
    val choices: List<ChunkChoice>,
    val usage: Usage? = null,
) {
    @Serializable
    data class ChunkChoice(
        val index: Int = 0,
        val delta: Delta,
        @SerialName("finish_reason") val finishReason: String? = null,
    )

    @Serializable
    data class Delta(val role: String? = null, val content: String? = null)
}

@Serializable
data class ModelObject(
    val id: String,
    @SerialName("object") val obj: String = "model",
    val created: Long = 0,
    @SerialName("owned_by") val ownedBy: String = "llm-mobile-lighthouse",
)

@Serializable
data class ModelList(
    @SerialName("object") val obj: String = "list",
    val data: List<ModelObject>,
)

@Serializable
data class ErrorResponse(val error: ErrorBody) {
    @Serializable
    data class ErrorBody(val message: String, val type: String, val code: String? = null)

    companion object {
        fun of(message: String, type: String, code: String? = null) = ErrorResponse(ErrorBody(message, type, code))
    }
}
