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
data class ModelInfo(
    val id: String,
    val default: Boolean = false,
    val available: Boolean = true,
    /** Readable name ("Claude Opus 5.5"); older servers send none. */
    val label: String? = null,
    val provider: String? = null,
    @SerialName("provider_name") val providerName: String? = null,
    /** Runs on the server's own machine (Ollama, LM Studio): no third-party company sees the chat. */
    val local: Boolean = false,
    /** ready, unknown, degraded, not_configured, key_rejected, unreachable, not_found. */
    val status: String = "unknown",
    @SerialName("status_message") val statusMessage: String? = null,
) {
    val displayName: String get() = label ?: id
}

@Serializable
data class FallbackPolicy(val max: Int = 0, val order: List<String>? = null)

@Serializable
data class ModelList(val models: List<ModelInfo>, val fallback: FallbackPolicy? = null)

@Serializable
data class ProviderStatus(
    val id: String,
    val name: String,
    val local: Boolean = false,
    val configured: Boolean = false,
    val status: String = "unknown",
    @SerialName("checked_at") val checkedAt: Double? = null,
    @SerialName("models_listed") val modelsListed: Int? = null,
)

@Serializable
data class ProviderCheck(val providers: List<ProviderStatus>, val models: List<ModelInfo>)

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
    @SerialName("model_label") val modelLabel: String? = null,
    /** The model asked first, when it failed and a backup model wrote this reply. */
    @SerialName("fallback_from") val fallbackFrom: String? = null,
    @SerialName("fallback_from_label") val fallbackFromLabel: String? = null,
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
    /** Let another model answer if this one fails before writing anything. */
    @SerialName("allow_fallback") val allowFallback: Boolean = false,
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
    @SerialName("model_label") val modelLabel: String? = null,
)

@Serializable
data class FallbackData(
    @SerialName("from_model") val fromModel: String,
    @SerialName("from_label") val fromLabel: String? = null,
    @SerialName("to_model") val toModel: String,
    @SerialName("to_label") val toLabel: String? = null,
    val code: String,
    val message: String,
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
    val model: String? = null,
    @SerialName("model_label") val modelLabel: String? = null,
    val usage: Usage = Usage(),
    val truncated: Boolean = false,
)

@Serializable
data class CancelledData(@SerialName("message_id") val messageId: String)

/** One event of a /v1/chat reply stream. */
sealed interface ChatEvent {
    data class Started(val task: TaskStarted) : ChatEvent
    /** The chosen model failed before writing anything; another one answers. */
    data class Fallback(val data: FallbackData) : ChatEvent
    data class Delta(val text: String) : ChatEvent
    data class Done(val data: DoneData) : ChatEvent
    data class Failed(val error: ErrorBody) : ChatEvent
    data class Cancelled(val messageId: String) : ChatEvent
}
