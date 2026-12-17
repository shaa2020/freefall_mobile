package app.freefall.mobile.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.freefall.mobile.data.ApiException
import app.freefall.mobile.data.ChatEvent
import app.freefall.mobile.data.ChatService
import app.freefall.mobile.data.ErrorBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class MessageStatus { COMPLETE, STREAMING, CANCELLED, ERROR }

data class UiMessage(
    val id: String,
    val role: Role,
    val text: String,
    val status: MessageStatus = MessageStatus.COMPLETE,
    /** Readable name of the model that wrote this reply. */
    val modelLabel: String? = null,
    /** The model asked first, when it failed and [modelLabel] answered instead. */
    val fallbackFromLabel: String? = null,
) {
    enum class Role { USER, ASSISTANT }
}

data class UiError(val message: String, val nextStep: String?, val retryable: Boolean)

data class ChatUiState(
    val conversationId: String? = null,
    val messages: List<UiMessage> = emptyList(),
    val input: String = "",
    val loadingConversation: Boolean = false,
    val streaming: Boolean = false,
    val taskId: String? = null,
    val model: String? = null,
    val error: UiError? = null,
    /** The message to resend with Retry, when the last send failed. */
    val retryText: String? = null,
) {
    val canSend: Boolean get() = input.isNotBlank() && !streaming && !loadingConversation
}

/**
 * One conversation. Sends a message, streams the reply into the list, stops it,
 * retries a failed send and loads an earlier conversation. The server is the
 * source of truth for history; the list here is what the screen shows.
 */
class ChatViewModel(
    private val service: ChatService,
    private val selectedModel: suspend () -> String?,
    private val onNetworkTrouble: () -> Unit = {},
    private val allowFallback: suspend () -> Boolean = { false },
) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private var streamJob: Job? = null

    fun onInputChange(text: String) = _state.update { it.copy(input = text) }

    fun dismissError() = _state.update { it.copy(error = null) }

    fun send() {
        val text = _state.value.input.trim()
        if (text.isEmpty() || _state.value.streaming) return
        _state.update { it.copy(input = "") }
        start(text)
    }

    fun retry() {
        val text = _state.value.retryText ?: return
        if (_state.value.streaming) return
        // Drop the failed attempt from the list; it is sent again as a new turn.
        _state.update { s ->
            val trimmed = s.messages.dropLastWhile { it.role == UiMessage.Role.ASSISTANT && it.status == MessageStatus.ERROR }
            s.copy(messages = trimmed.dropLastWhile { it.role == UiMessage.Role.USER && it.text == text })
        }
        start(text)
    }

    fun stop() {
        val s = _state.value
        if (!s.streaming) return
        val task = s.taskId
        if (task == null) {
            streamJob?.cancel()
            return
        }
        viewModelScope.launch {
            try {
                service.cancel(task) // the server ends the stream with `cancelled` and keeps the partial text
            } catch (e: ApiException) {
                streamJob?.cancel() // closing the connection stops the reply on the server too
            }
        }
    }

    fun newConversation() {
        streamJob?.cancel()
        _state.value = ChatUiState(input = _state.value.input)
    }

    fun load(conversationId: String) {
        if (_state.value.conversationId == conversationId && _state.value.messages.isNotEmpty()) return
        streamJob?.cancel()
        _state.value = ChatUiState(conversationId = conversationId, loadingConversation = true)
        viewModelScope.launch {
            try {
                val detail = service.conversation(conversationId)
                _state.update {
                    it.copy(
                        loadingConversation = false,
                        messages = detail.messages.map { m ->
                            UiMessage(
                                id = m.id,
                                role = if (m.role == "user") UiMessage.Role.USER else UiMessage.Role.ASSISTANT,
                                text = m.content,
                                status = when (m.status) {
                                    "cancelled" -> MessageStatus.CANCELLED
                                    "error", "streaming" -> MessageStatus.ERROR
                                    else -> MessageStatus.COMPLETE
                                },
                                modelLabel = if (m.role == "user") null else m.modelLabel ?: m.model,
                                fallbackFromLabel = m.fallbackFromLabel ?: m.fallbackFrom,
                            )
                        },
                    )
                }
            } catch (e: ApiException) {
                _state.update { it.copy(loadingConversation = false, error = e.toUi()) }
                if (e.code == "network") onNetworkTrouble()
            }
        }
    }

    private fun start(text: String) {
        val userMsg = UiMessage(localId(), UiMessage.Role.USER, text)
        val reply = UiMessage(localId(), UiMessage.Role.ASSISTANT, "", MessageStatus.STREAMING)
        _state.update {
            it.copy(messages = it.messages + userMsg + reply, streaming = true, error = null, retryText = null, taskId = null)
        }
        streamJob = viewModelScope.launch {
            var replyId = reply.id
            try {
                service.chat(text, _state.value.conversationId, selectedModel(), allowFallback()).collect { event ->
                    when (event) {
                        is ChatEvent.Started -> {
                            val oldId = replyId
                            replyId = event.task.assistantMessageId
                            _state.update { s ->
                                s.copy(
                                    conversationId = event.task.conversationId,
                                    taskId = event.task.taskId,
                                    model = event.task.model,
                                    messages = s.messages.map { m ->
                                        when (m.id) {
                                            userMsg.id -> m.copy(id = event.task.userMessageId)
                                            oldId -> m.copy(id = replyId, modelLabel = event.task.modelLabel ?: event.task.model)
                                            else -> m
                                        }
                                    },
                                )
                            }
                        }
                        is ChatEvent.Fallback -> {
                            val f = event.data
                            _state.update { it.copy(model = f.toModel) }
                            updateReply(replyId) {
                                it.copy(modelLabel = f.toLabel ?: f.toModel, fallbackFromLabel = f.fromLabel ?: f.fromModel)
                            }
                        }
                        is ChatEvent.Delta -> updateReply(replyId) { it.copy(text = it.text + event.text) }
                        is ChatEvent.Done -> {
                            val label = event.data.modelLabel ?: event.data.model
                            updateReply(replyId) { it.copy(status = MessageStatus.COMPLETE, modelLabel = label ?: it.modelLabel) }
                            finish()
                        }
                        is ChatEvent.Cancelled -> {
                            updateReply(replyId) { it.copy(status = MessageStatus.CANCELLED) }
                            finish()
                        }
                        is ChatEvent.Failed -> {
                            updateReply(replyId) { it.copy(status = MessageStatus.ERROR) }
                            finish(error = event.error.toUi(), retryText = text)
                        }
                    }
                }
                if (_state.value.streaming) finish() // defensive: the API always ends with a terminal event
            } catch (e: CancellationException) {
                updateReply(replyId) { it.copy(status = MessageStatus.CANCELLED) }
                finish()
                throw e
            } catch (e: ApiException) {
                removeEmptyReply(replyId)
                finish(error = e.toUi(), retryText = text)
                if (e.code == "network" || e.code == "stream_ended") onNetworkTrouble()
            }
        }
    }

    private fun updateReply(id: String, change: (UiMessage) -> UiMessage) =
        _state.update { s -> s.copy(messages = s.messages.map { if (it.id == id) change(it) else it }) }

    private fun removeEmptyReply(id: String) = _state.update { s ->
        s.copy(messages = s.messages.mapNotNull { m ->
            when {
                m.id != id -> m
                m.text.isEmpty() -> null
                else -> m.copy(status = MessageStatus.ERROR)
            }
        })
    }

    private fun finish(error: UiError? = null, retryText: String? = null) =
        _state.update { it.copy(streaming = false, taskId = null, error = error, retryText = retryText) }

    private fun localId() = "local-" + UUID.randomUUID()
}

fun ApiException.toUi() = UiError(message, nextStep, retryable)
fun ErrorBody.toUi() = UiError(message, nextStep, retryable)
