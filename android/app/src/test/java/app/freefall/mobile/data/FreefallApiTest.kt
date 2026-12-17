package app.freefall.mobile.data

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class FreefallApiTest {
    private lateinit var server: MockWebServer
    private var token: String? = null
    private lateinit var api: FreefallApi

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        val base = server.url("/").toString()
        api = FreefallApi(object : ServerConfig {
            override suspend fun baseUrl() = base
            override suspend fun accessToken() = token
        })
    }

    @After fun tearDown() = server.close()

    private fun json(code: Int, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    @Test fun healthAndBearerToken() = runBlocking {
        token = "t".repeat(40)
        server.enqueue(json(200, """{"status":"ok","version":"0.1.0","api_version":1,"env":"development","default_model":"dev:echo","default_model_available":true,"extra":"ignored"}"""))
        val h = api.health()
        assertEquals("dev:echo", h.defaultModel)
        val req = server.takeRequest()
        assertEquals("/v1/health", req.url.encodedPath)
        assertEquals("Bearer " + "t".repeat(40), req.headers["Authorization"])
    }

    @Test fun noTokenMeansNoAuthorizationHeader() = runBlocking {
        server.enqueue(json(200, """{"user_id":"dev-user"}"""))
        assertEquals("dev-user", api.me().userId)
        assertEquals(null, server.takeRequest().headers["Authorization"])
    }

    @Test fun structuredErrorsBecomeApiExceptions() = runBlocking {
        server.enqueue(json(503, """{"error":{"code":"provider_not_configured","message":"No key.","retryable":false,"next_step":"Pick another model."}}"""))
        try {
            api.conversations()
            fail("expected an error")
        } catch (e: ApiException) {
            assertEquals("provider_not_configured", e.code)
            assertEquals("Pick another model.", e.nextStep)
            assertEquals(503, e.httpStatus)
        }
    }

    @Test fun unstructuredErrorsAreStillReadable() = runBlocking {
        server.enqueue(MockResponse.Builder().code(502).body("<html>bad gateway</html>").build())
        try {
            api.health()
            fail("expected an error")
        } catch (e: ApiException) {
            assertEquals("http_502", e.code)
            assertTrue(e.retryable)
        }
    }

    @Test fun searchQueryIsEncoded() = runBlocking {
        server.enqueue(json(200, """{"conversations":[]}"""))
        api.conversations("rain & coat")
        assertEquals("rain & coat", server.takeRequest().url.queryParameter("q"))
    }

    @Test fun chatStreamsEventsInOrder() = runBlocking {
        val sse = buildString {
            append("event: task\ndata: {\"task_id\":\"t1\",\"conversation_id\":\"c1\",\"user_message_id\":\"u1\",\"assistant_message_id\":\"a1\",\"model\":\"dev:echo\"}\n\n")
            append("event: delta\ndata: {\"text\":\"Hel\"}\n\n")
            append("event: delta\ndata: {\"text\":\"lo\"}\n\n")
            append("event: done\ndata: {\"message_id\":\"a1\",\"usage\":{\"input_tokens\":3,\"output_tokens\":2},\"truncated\":false}\n\n")
        }
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/event-stream").body(sse).build())
        val events = api.chat("hi", null, "dev:echo").toList()
        assertTrue(events[0] is ChatEvent.Started)
        assertEquals("Hello", events.filterIsInstance<ChatEvent.Delta>().joinToString("") { it.text })
        assertEquals(2, (events.last() as ChatEvent.Done).data.usage.outputTokens)
        val req = server.takeRequest()
        assertEquals("/v1/chat", req.url.encodedPath)
        val body = req.body!!.utf8()
        assertTrue(body.contains("\"message\":\"hi\"") && body.contains("\"model\":\"dev:echo\""))
        assertTrue(!body.contains("conversation_id")) // explicitNulls = false
    }

    @Test fun chatErrorBeforeStreamingIsAnException() = runBlocking {
        server.enqueue(json(400, """{"error":{"code":"model_not_allowed","message":"Nope.","retryable":false,"next_step":null}}"""))
        try {
            api.chat("hi", null, "bad").toList()
            fail("expected an error")
        } catch (e: ApiException) {
            assertEquals("model_not_allowed", e.code)
        }
    }

    @Test fun streamThatEndsEarlyIsReported() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body("event: delta\ndata: {\"text\":\"x\"}\n\n").build())
        try {
            api.chat("hi", null, null).toList()
            fail("expected an error")
        } catch (e: ApiException) {
            assertEquals("stream_ended", e.code)
        }
    }

    @Test fun unreachableServerIsANetworkError() = runBlocking {
        server.close()
        try {
            api.health()
            fail("expected an error")
        } catch (e: ApiException) {
            assertEquals("network", e.code)
            assertTrue(e.nextStep!!.contains("adb reverse"))
        }
    }
}
