package app.freefall.mobile.ui.chat

import app.freefall.mobile.data.ApiException
import app.freefall.mobile.data.ChatEvent
import app.freefall.mobile.data.ChatService
import app.freefall.mobile.data.ConversationDetail
import app.freefall.mobile.data.DoneData
import app.freefall.mobile.data.ErrorBody
import app.freefall.mobile.data.FallbackData
import app.freefall.mobile.data.StoredMessage
import app.freefall.mobile.data.TaskStarted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    private class FakeService : ChatService {
        var script: (String) -> Flow<ChatEvent> = { flow { } }
        val sent = mutableListOf<Pair<String, String?>>()
        val fallbackAllowed = mutableListOf<Boolean>()
        val cancelled = mutableListOf<String>()
        var stream: Channel<ChatEvent>? = null
        override fun chat(message: String, conversationId: String?, model: String?, allowFallback: Boolean): Flow<ChatEvent> {
            sent += message to conversationId
            fallbackAllowed += allowFallback
            return script(message)
        }
        override suspend fun cancel(taskId: String) {
            cancelled += taskId
            stream?.send(ChatEvent.Cancelled("a1"))
            stream?.close()
        }
        override suspend fun conversation(id: String) = ConversationDetail(
            id, "Old", 1.0, 2.0,
            listOf(
                StoredMessage("m1", id, "user", "hello", "complete", createdAt = 1.0),
                StoredMessage("m2", id, "assistant", "partial", "cancelled", createdAt = 2.0),
                StoredMessage(
                    "m3", id, "assistant", "backup reply", "complete", model = "openai:gpt-6-luna", createdAt = 3.0,
                    modelLabel = "GPT-6 Luna", fallbackFrom = "anthropic:claude-opus-5-5", fallbackFromLabel = "Claude Opus 5.5",
                ),
            ),
        )
    }

    private val started = ChatEvent.Started(TaskStarted("t1", "c1", "u1", "a1", "dev:echo"))
    private lateinit var service: FakeService
    private var troubles = 0
    private lateinit var vm: ChatViewModel

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        service = FakeService()
        vm = ChatViewModel(service, selectedModel = { null }, onNetworkTrouble = { troubles++ })
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun sendStreamsAReplyAndAdoptsServerIds() = runTest(dispatcher) {
        service.script = { flow { emit(started); emit(ChatEvent.Delta("Hi ")); emit(ChatEvent.Delta("there")); emit(ChatEvent.Done(DoneData("a1"))) } }
        vm.onInputChange("  hello  ")
        assertTrue(vm.state.value.canSend)
        vm.send()
        assertEquals("", vm.state.value.input)
        assertTrue(vm.state.value.streaming)
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.streaming)
        assertEquals("c1", s.conversationId)
        assertEquals(listOf("u1" to "hello", "a1" to "Hi there"), s.messages.map { it.id to it.text })
        assertEquals(MessageStatus.COMPLETE, s.messages.last().status)
        assertEquals(listOf("hello" to null), service.sent)
    }

    @Test fun nextMessageContinuesTheConversation() = runTest(dispatcher) {
        service.script = { flow { emit(started); emit(ChatEvent.Done(DoneData("a1"))) } }
        vm.onInputChange("one"); vm.send(); advanceUntilIdle()
        vm.onInputChange("two"); vm.send(); advanceUntilIdle()
        assertEquals("c1", service.sent.last().second)
    }

    @Test fun providerErrorKeepsPartialTextAndOffersRetry() = runTest(dispatcher) {
        service.script = { flow { emit(started); emit(ChatEvent.Delta("par")); emit(ChatEvent.Failed(ErrorBody("provider_rate_limited", "Busy.", true, "Wait."))) } }
        vm.onInputChange("q"); vm.send(); advanceUntilIdle()
        val s = vm.state.value
        assertEquals("Busy.", s.error?.message)
        assertEquals("q", s.retryText)
        assertEquals(MessageStatus.ERROR, s.messages.last().status)
        assertEquals("par", s.messages.last().text)

        service.script = { flow { emit(started); emit(ChatEvent.Delta("ok")); emit(ChatEvent.Done(DoneData("a1"))) } }
        vm.retry(); advanceUntilIdle()
        val after = vm.state.value
        assertNull(after.error)
        assertEquals(listOf("q", "ok"), after.messages.map { it.text })
    }

    @Test fun networkFailureRemovesEmptyReplyAndChecksConnection() = runTest(dispatcher) {
        service.script = { flow { throw ApiException.network(java.io.IOException("refused")) } }
        vm.onInputChange("q"); vm.send(); advanceUntilIdle()
        val s = vm.state.value
        assertEquals(listOf("q"), s.messages.map { it.text })
        assertEquals("q", s.retryText)
        assertEquals(1, troubles)
    }

    @Test fun stopAsksTheServerToCancel() = runTest(dispatcher) {
        val ch = Channel<ChatEvent>(Channel.UNLIMITED)
        service.stream = ch
        service.script = { ch.receiveAsFlow() }
        vm.onInputChange("long"); vm.send()
        ch.send(started); ch.send(ChatEvent.Delta("some"))
        advanceUntilIdle()
        assertEquals("t1", vm.state.value.taskId)
        vm.stop(); advanceUntilIdle()
        assertEquals(listOf("t1"), service.cancelled)
        val s = vm.state.value
        assertFalse(s.streaming)
        assertEquals(MessageStatus.CANCELLED, s.messages.last().status)
        assertEquals("some", s.messages.last().text)
    }

    @Test fun stopBeforeTheServerAnsweredCancelsLocally() = runTest(dispatcher) {
        service.script = { flow { awaitCancellation() } }
        vm.onInputChange("q"); vm.send(); advanceUntilIdle()
        vm.stop(); advanceUntilIdle()
        assertFalse(vm.state.value.streaming)
        assertTrue(service.cancelled.isEmpty())
    }

    @Test fun loadShowsAStoredConversation() = runTest(dispatcher) {
        vm.load("c9"); advanceUntilIdle()
        val s = vm.state.value
        assertEquals("c9", s.conversationId)
        assertEquals(listOf(MessageStatus.COMPLETE, MessageStatus.CANCELLED, MessageStatus.COMPLETE), s.messages.map { it.status })
    }

    @Test fun blankInputCannotBeSent() = runTest(dispatcher) {
        vm.onInputChange("   ")
        assertFalse(vm.state.value.canSend)
        vm.send(); advanceUntilIdle()
        assertTrue(service.sent.isEmpty())
    }

    @Test fun fallbackNamesTheModelThatAnswered() = runTest(dispatcher) {
        val fb = FallbackData("anthropic:claude-opus-5-5", "Claude Opus 5.5", "openai:gpt-6-luna", "GPT-6 Luna",
            "provider_unavailable", "The AI provider could not be reached.")
        service.script = { flow {
            emit(ChatEvent.Started(TaskStarted("t1", "c1", "u1", "a1", "anthropic:claude-opus-5-5", "Claude Opus 5.5")))
            emit(ChatEvent.Fallback(fb))
            emit(ChatEvent.Delta("Backup answer"))
            emit(ChatEvent.Done(DoneData("a1", model = "openai:gpt-6-luna", modelLabel = "GPT-6 Luna")))
        } }
        vm = ChatViewModel(service, selectedModel = { null }, allowFallback = { true })
        vm.onInputChange("hello")
        vm.send()
        advanceUntilIdle()
        val reply = vm.state.value.messages.last()
        assertEquals("Backup answer", reply.text)
        assertEquals("GPT-6 Luna", reply.modelLabel)
        assertEquals("Claude Opus 5.5", reply.fallbackFromLabel)
        assertEquals("openai:gpt-6-luna", vm.state.value.model)
        assertEquals(listOf(true), service.fallbackAllowed)
        assertNull(vm.state.value.error)
    }

    @Test fun repliesNameTheirModelAndFallbackIsOffUnlessAllowed() = runTest(dispatcher) {
        service.script = { flow {
            emit(ChatEvent.Started(TaskStarted("t1", "c1", "u1", "a1", "dev:echo", "Echo (development)")))
            emit(ChatEvent.Delta("Hi"))
            emit(ChatEvent.Done(DoneData("a1", model = "dev:echo", modelLabel = "Echo (development)")))
        } }
        vm.onInputChange("hello")
        vm.send()
        advanceUntilIdle()
        val reply = vm.state.value.messages.last()
        assertEquals("Echo (development)", reply.modelLabel)
        assertNull(reply.fallbackFromLabel)
        assertEquals(listOf(false), service.fallbackAllowed) // the default lambda: never unless the user allows it
    }

    @Test fun storedBackupRepliesKeepTheirNote() = runTest(dispatcher) {
        vm.load("c9")
        advanceUntilIdle()
        val backup = vm.state.value.messages.last()
        assertEquals("GPT-6 Luna", backup.modelLabel)
        assertEquals("Claude Opus 5.5", backup.fallbackFromLabel)
        assertNull(vm.state.value.messages.first().modelLabel) // user messages have no model
    }
}
