package app.freefall.mobile.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Where to talk to and with which credentials; read fresh for every request. */
interface ServerConfig {
    suspend fun baseUrl(): String
    suspend fun accessToken(): String?
}

/** The client side of the Freefall Mobile API v1. */
class FreefallApi(
    private val config: ServerConfig,
    client: OkHttpClient = defaultClient(),
) : ChatService {
    private val client = client
    // Replies stream for as long as the model writes; only the connect is bounded.
    private val streamClient = client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()

    suspend fun health(): Health = get("v1/health")
    suspend fun me(): Me = get("v1/me")
    suspend fun models(): ModelList = get("v1/models")

    /** Ask the server to check its providers again now (it limits how often). */
    suspend fun checkProviders(): ProviderCheck = send("POST", "v1/providers/check", "{}")

    suspend fun conversations(query: String? = null): ConversationList =
        get("v1/conversations") { if (!query.isNullOrBlank()) addQueryParameter("q", query.trim()) }

    override suspend fun conversation(id: String): ConversationDetail = get("v1/conversations/$id")

    suspend fun rename(id: String, title: String): ConversationSummary =
        send("PATCH", "v1/conversations/$id", json.encodeToString(RenameRequest.serializer(), RenameRequest(title)))

    suspend fun delete(id: String) {
        execute(request("DELETE", url("v1/conversations/$id"), null)).close()
    }

    override suspend fun cancel(taskId: String) {
        execute(request("POST", url("v1/tasks/$taskId/cancel"), EMPTY_JSON)).close()
    }

    /**
     * Send a message and stream the reply. Cancelling the collector closes the
     * connection, which also stops the reply on the server.
     */
    override fun chat(message: String, conversationId: String?, model: String?, allowFallback: Boolean): Flow<ChatEvent> = flow {
        val body = json.encodeToString(ChatRequest.serializer(), ChatRequest(message, conversationId, model, allowFallback))
        val call = streamClient.newCall(
            request("POST", url("v1/chat"), body.toRequestBody(JSON)).newBuilder()
                .header("Accept", "text/event-stream").build(),
        )
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        try {
            val response = try {
                call.execute()
            } catch (e: IOException) {
                currentCoroutineContext()[Job]?.let { if (it.isCancelled) throw CancellationException("cancelled") }
                throw ApiException.network(e)
            }
            response.use {
                if (!it.isSuccessful) throw errorOf(it)
                val source = it.body.source()
                val parser = SseParser()
                var ended = false
                while (!ended) {
                    val line = try {
                        source.readUtf8Line()
                    } catch (e: IOException) {
                        currentCoroutineContext()[Job]?.let { j -> if (j.isCancelled) throw CancellationException("cancelled") }
                        throw ApiException.network(e)
                    } ?: break
                    val event = parser.feed(line) ?: continue
                    val decoded = decode(event) ?: continue
                    emit(decoded)
                    ended = decoded is ChatEvent.Done || decoded is ChatEvent.Failed || decoded is ChatEvent.Cancelled
                }
                if (!ended) {
                    parser.finish()?.let { e -> decode(e)?.let { d -> emit(d); ended = true } }
                }
                if (!ended) throw ApiException("stream_ended", "The reply stopped before it finished.", retryable = true)
            }
        } finally {
            handle?.dispose()
        }
    }.flowOn(Dispatchers.IO)

    // -- plumbing ----------------------------------------------------------

    private fun decode(event: SseParser.Event): ChatEvent? = try {
        when (event.name) {
            "task" -> ChatEvent.Started(json.decodeFromString(TaskStarted.serializer(), event.data))
            "fallback" -> ChatEvent.Fallback(json.decodeFromString(FallbackData.serializer(), event.data))
            "delta" -> ChatEvent.Delta(json.decodeFromString(DeltaData.serializer(), event.data).text)
            "done" -> ChatEvent.Done(json.decodeFromString(DoneData.serializer(), event.data))
            "error" -> ChatEvent.Failed(json.decodeFromString(ErrorBody.serializer(), event.data))
            "cancelled" -> ChatEvent.Cancelled(json.decodeFromString(CancelledData.serializer(), event.data).messageId)
            else -> null // newer servers may add events; ignore what we do not know
        }
    } catch (e: SerializationException) {
        throw ApiException.badResponse(e)
    }

    private suspend fun url(path: String, query: (HttpUrl.Builder.() -> Unit)? = null): HttpUrl {
        val base = config.baseUrl().trimEnd('/') + "/"
        val parsed = base.toHttpUrlOrNull()
            ?: throw ApiException("bad_server_url", "The server address is not a valid URL.", nextStep = "Fix it in Settings.")
        val builder = parsed.newBuilder().addPathSegments(path)
        query?.invoke(builder)
        return builder.build()
    }

    private suspend fun request(method: String, url: HttpUrl, body: okhttp3.RequestBody?): Request {
        val builder = Request.Builder().url(url).method(method, body).header("Accept", "application/json")
        config.accessToken()?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
        return builder.build()
    }

    private suspend inline fun <reified T> get(path: String, noinline query: (HttpUrl.Builder.() -> Unit)? = null): T {
        execute(request("GET", url(path, query), null)).use { return parse(it) }
    }

    private suspend inline fun <reified T> send(method: String, path: String, body: String): T {
        execute(request(method, url(path), body.toRequestBody(JSON))).use { return parse(it) }
    }

    private inline fun <reified T> parse(response: Response): T = try {
        json.decodeFromString<T>(response.body.string())
    } catch (e: SerializationException) {
        throw ApiException.badResponse(e)
    } catch (e: IllegalArgumentException) {
        throw ApiException.badResponse(e)
    }

    private suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) {
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw ApiException.network(e)
        }
        if (!response.isSuccessful) {
            response.use { throw errorOf(it) }
        }
        response
    }

    private fun errorOf(response: Response): ApiException {
        val text = try {
            response.body.string()
        } catch (_: IOException) {
            ""
        }
        return try {
            ApiException.fromBody(json.decodeFromString(ErrorEnvelope.serializer(), text).error, response.code)
        } catch (_: Exception) {
            ApiException.unexpected(response.code)
        }
    }

    companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        private val EMPTY_JSON = "{}".toRequestBody(JSON)
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
