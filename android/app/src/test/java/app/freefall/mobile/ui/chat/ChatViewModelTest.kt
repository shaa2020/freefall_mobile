package app.freefall.mobile.ui.chat

import app.freefall.mobile.data.ApiException
import app.freefall.mobile.data.ChatEvent
import app.freefall.mobile.data.ChatService
import app.freefall.mobile.data.ConversationDetail
import app.freefall.mobile.data.DoneData
import app.freefall.mobile.data.ErrorBody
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
        val cancelled = mutableListOf<String>()
        var stream: Channel<ChatEvent>? = null
        override fun chat(message: String, conversationId: String?, model: String?): Flow<ChatEvent> {
            sent += message to conversationId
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
        assertEquals(listOf(MessageStatus.COMPLETE, MessageStatus.CANCELLED), s.messages.map { it.status })
    }

    @Test fun blankInputCannotBeSent() = runTest(dispatcher) {
        vm.onInputChange("   ")
        assertFalse(vm.state.value.canSend)
        vm.send(); advanceUntilIdle()
        assertTrue(service.sent.isEmpty())
    }
}
