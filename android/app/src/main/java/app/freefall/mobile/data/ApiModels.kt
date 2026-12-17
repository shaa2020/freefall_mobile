package app.freefall.mobile.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Wire types of the Freefall Mobile API v1 (backend/src/freefall_mobile_api/app.py). */

@Serializable
data class Health(
    val status: String,
    val version: String,
    @SerialName("api_version") val apiVersion: Int,
    val env: String,
    @SerialName("default_model") val defaultModel: String,
    @SerialName("default_model_available") val defaultModelAvailable: Boolean,
)

@Serializable
data class Me(@SerialName("user_id") val userId: String)

@Serializable
data class ModelInfo(val id: String, val default: Boolean = false, val available: Boolean = true)

@Serializable
data class ModelList(val models: List<ModelInfo>)

@Serializable
data class ConversationSummary(
    val id: String,
    val title: String,
    @SerialName("created_at") val createdAt: Double,
    @SerialName("updated_at") val updatedAt: Double,
)

@Serializable
data class ConversationList(val conversations: List<ConversationSummary>)

@Serializable
data class StoredMessage(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    val role: String,
    val content: String,
    val status: String,
    val model: String? = null,
    @SerialName("input_tokens") val inputTokens: Int? = null,
    @SerialName("output_tokens") val outputTokens: Int? = null,
    @SerialName("created_at") val createdAt: Double,
)

@Serializable
data class ConversationDetail(
    val id: String,
    val title: String,
    @SerialName("created_at") val createdAt: Double,
    @SerialName("updated_at") val updatedAt: Double,
    val messages: List<StoredMessage>,
)

@Serializable
data class ChatRequest(
    val message: String,
    @SerialName("conversation_id") val conversationId: String? = null,
    val model: String? = null,
)

@Serializable
data class RenameRequest(val title: String)

@Serializable
data class ErrorBody(
    val code: String,
    val message: String,
    val retryable: Boolean = false,
    @SerialName("next_step") val nextStep: String? = null,
)

@Serializable
data class ErrorEnvelope(val error: ErrorBody)

@Serializable
data class TaskStarted(
    @SerialName("task_id") val taskId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("user_message_id") val userMessageId: String,
    @SerialName("assistant_message_id") val assistantMessageId: String,
    val model: String,
)

@Serializable
data class DeltaData(val text: String)

@Serializable
data class Usage(
    @SerialName("input_tokens") val inputTokens: Int? = null,
    @SerialName("output_tokens") val outputTokens: Int? = null,
)

@Serializable
data class DoneData(
    @SerialName("message_id") val messageId: String,
    val usage: Usage = Usage(),
    val truncated: Boolean = false,
)

@Serializable
data class CancelledData(@SerialName("message_id") val messageId: String)

/** One event of a /v1/chat reply stream. */
sealed interface ChatEvent {
    data class Started(val task: TaskStarted) : ChatEvent
    data class Delta(val text: String) : ChatEvent
    data class Done(val data: DoneData) : ChatEvent
    data class Failed(val error: ErrorBody) : ChatEvent
    data class Cancelled(val messageId: String) : ChatEvent
}
