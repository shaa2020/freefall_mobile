package app.freefall.mobile.data

import kotlinx.coroutines.flow.Flow

/** What the chat screen needs from the server. FreefallApi implements it; tests fake it. */
interface ChatService {
    fun chat(message: String, conversationId: String?, model: String?, allowFallback: Boolean = false): Flow<ChatEvent>
    suspend fun cancel(taskId: String)
    suspend fun conversation(id: String): ConversationDetail
}
