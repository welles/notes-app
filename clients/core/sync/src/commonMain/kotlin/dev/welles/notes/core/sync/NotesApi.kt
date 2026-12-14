package dev.welles.notes.core.sync

import dev.welles.notes.core.model.ImageRef
import dev.welles.notes.core.model.MetaResponse
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.core.model.PROTOCOL_VERSION
import dev.welles.notes.core.model.PullResponse
import dev.welles.notes.core.model.PushEnvelope
import dev.welles.notes.core.model.PushRequest
import dev.welles.notes.core.model.PushResponse
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.sse
import io.ktor.client.plugins.timeout
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

sealed class ApiException(message: String) : Exception(message) {
    /** 401/403 or Cloudflare Access login page instead of JSON → "Zugangsdaten prüfen". */
    class Unauthorized(detail: String) : ApiException("Zugangsdaten ungültig ($detail)")
    /** 426: this client's protocol is no longer supported – sync paused until update. */
    class ProtocolUnsupported : ApiException("Protokoll wird vom Server nicht mehr unterstützt")
    class Http(val status: Int, body: String) : ApiException("HTTP $status: ${body.take(200)}")
    /** [timedOut]: sent, but no answer in time (the server may still be working on it). */
    class Network(override val cause: Throwable, val timedOut: Boolean = false) : ApiException(cause.message ?: cause.toString())
}

interface NotesApi {
    suspend fun meta(): MetaResponse
    /** [types]: only these entity types (capability `sync.types`); null = all. The cursor still advances past the others. */
    suspend fun pull(since: Long, limit: Int, types: Set<String>? = null): PullResponse
    suspend fun push(changes: List<PushEnvelope>): PushResponse

    /**
     * Live hints (capability `sync.events`): the latest server version, first on connect, then on every change.
     * With [types] (capability `sync.types`) only changes of those types send a hint.
     */
    fun events(types: Set<String>? = null): Flow<Long> = emptyFlow()

    /** Uploads an image (capability `images`); uploading one the server already has does no harm. */
    suspend fun putImage(ref: ImageRef, bytes: ByteArray): Unit = throw UnsupportedOperationException("images")

    /** An uploaded image; null when the server has none. */
    suspend fun image(ref: ImageRef): ByteArray? = null

    /** A module's own endpoint outside the sync (e.g. the history of an idea): the JSON at [path]; null when not found. */
    suspend fun getJson(path: String): JsonElement? = throw UnsupportedOperationException(path)

    /** POST without a body to a module's own endpoint; false when not found. */
    suspend fun post(path: String): Boolean = throw UnsupportedOperationException(path)

    /**
     * POST [body] as JSON to a module's own endpoint, waiting up to [timeoutMillis] (an AI may take minutes). The JSON
     * answer ([JsonNull] for none), null when not found; other errors as [ApiException.Http].
     */
    suspend fun postJson(path: String, body: JsonElement, timeoutMillis: Long = 60_000): JsonElement? = throw UnsupportedOperationException(path)

    /**
     * POST [body] as JSON to a module's endpoint that answers with server-sent events (e.g. Claude's answer, streamed):
     * event name to data, until the server ends the stream. Errors before the stream as [ApiException.Http] (404 too).
     */
    fun postEvents(path: String, body: JsonElement, timeoutMillis: Long = 900_000): Flow<Pair<String, String>> = throw UnsupportedOperationException(path)
}

/** Ktor implementation. Redirects are not followed: Cloudflare's login redirect must surface as [ApiException.Unauthorized]. */
class KtorNotesApi(private val config: ServerConfig, private val client: ClientInfo, engineClient: HttpClient = HttpClient()) : NotesApi {
    private val http = engineClient.config {
        followRedirects = false
        expectSuccess = false
        install(ContentNegotiation) { json(NotesJson) }
        install(HttpTimeout) { requestTimeoutMillis = 60_000; connectTimeoutMillis = 15_000 }
        install(SSE)
        defaultRequest {
            header("Notes-Client", client.header)
            header("Notes-Protocol", PROTOCOL_VERSION.toString())
            if (config.hasServiceToken) {
                header("CF-Access-Client-Id", config.clientId.trim())
                header("CF-Access-Client-Secret", config.clientSecret.trim())
            }
        }
    }
    private val base = config.url.trimEnd('/')

    override suspend fun meta(): MetaResponse = call(MetaResponse.serializer()) { http.get("$base/api/meta") }

    override suspend fun pull(since: Long, limit: Int, types: Set<String>?): PullResponse = call(PullResponse.serializer()) {
        http.get("$base/api/sync/changes") {
            parameter("since", since)
            parameter("limit", limit)
            if (types != null) parameter("types", types.sorted().joinToString(","))
        }
    }

    override suspend fun push(changes: List<PushEnvelope>): PushResponse = call(PushResponse.serializer()) {
        http.post("$base/api/sync/push") { json(); setBody(PushRequest(changes)) }
    }

    override fun events(types: Set<String>?): Flow<Long> = flow {
        try {
            http.sse("$base/api/sync/events", request = {
                if (types != null) parameter("types", types.sorted().joinToString(","))
                // Open-ended stream; heartbeats every 25 s keep the socket busy, so a dead connection shows up within 90 s.
                timeout { requestTimeoutMillis = Long.MAX_VALUE; socketTimeoutMillis = 90_000 }
            }) {
                incoming.collect { event ->
                    if (event.event == "changed") event.data?.trim()?.toLongOrNull()?.let { emit(it) }
                }
            }
        } catch (e: io.ktor.client.plugins.sse.SSEClientException) {
            val status = e.response?.status?.value
            throw if (status == 401 || status == 403 || status in 300..399) ApiException.Unauthorized("HTTP $status") else ApiException.Network(e)
        }
    }

    override suspend fun putImage(ref: ImageRef, bytes: ByteArray) {
        send {
            http.put("$base${ref.path}") {
                contentType(ContentType.parse(ref.contentType))
                setBody(bytes)
                timeout { requestTimeoutMillis = 180_000 }
            }
        }
    }

    override suspend fun image(ref: ImageRef): ByteArray? {
        val response = send(allow404 = true) { http.get("$base${ref.path}") }
        if (response.status.value == 404) return null
        if (!response.headers["Content-Type"].orEmpty().startsWith("image/")) throw ApiException.Unauthorized("Antwort ist kein Bild (Cloudflare-Login?)")
        if ((response.headers["Content-Length"]?.toLongOrNull() ?: 0) > MAX_IMAGE_BYTES) return null
        return try {
            response.bodyAsBytes()
        } catch (e: Exception) {
            throw ApiException.Network(e)
        }
    }

    override suspend fun getJson(path: String): JsonElement? {
        val response = send(allow404 = true) { http.get("$base$path") }
        if (response.status.value == 404) return null
        if (!response.headers["Content-Type"].orEmpty().contains("json")) throw ApiException.Unauthorized("Antwort ist kein JSON (Cloudflare-Login?)")
        return NotesJson.parseToJsonElement(response.bodyAsText())
    }

    override suspend fun post(path: String): Boolean = send(allow404 = true) { http.post("$base$path") }.status.value != 404

    override suspend fun postJson(path: String, body: JsonElement, timeoutMillis: Long): JsonElement? {
        val response = send(allow404 = true) {
            http.post("$base$path") {
                json()
                setBody(body)
                timeout { requestTimeoutMillis = timeoutMillis; socketTimeoutMillis = timeoutMillis }
            }
        }
        if (response.status.value == 404) return null
        val text = response.bodyAsText()
        if (text.isBlank()) return JsonNull
        if (!response.headers["Content-Type"].orEmpty().contains("json")) throw ApiException.Unauthorized("Antwort ist kein JSON (Cloudflare-Login?)")
        return NotesJson.parseToJsonElement(text)
    }

    override fun postEvents(path: String, body: JsonElement, timeoutMillis: Long): Flow<Pair<String, String>> = flow {
        try {
            http.sse("$base$path", request = {
                method = io.ktor.http.HttpMethod.Post
                json()
                setBody(body)
                // Between two events Claude may search the web for a while.
                timeout { requestTimeoutMillis = timeoutMillis; socketTimeoutMillis = 120_000 }
            }) {
                incoming.collect { event -> emit((event.event ?: "message") to (event.data ?: "")) }
            }
        } catch (e: io.ktor.client.plugins.sse.SSEClientException) {
            throw eventsFailure(e.response?.status?.value, e, e.cause)
        } catch (e: ApiException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ApiException.Network(e, timedOut = e is HttpRequestTimeoutException)
        }
    }

    private fun HttpRequestBuilder.json() = contentType(ContentType.Application.Json)

    private suspend fun <T> call(serializer: KSerializer<T>, request: suspend () -> HttpResponse): T {
        val response = send(request = request)
        val body = response.bodyAsText()
        val type = response.headers["Content-Type"].orEmpty()
        if (!type.contains("json")) throw ApiException.Unauthorized("Antwort ist kein JSON (Cloudflare-Login?)")
        return NotesJson.decodeFromString(serializer, body)
    }

    /** The response of [request] if it succeeded (or is a 404 and [allow404]); errors as [ApiException]. */
    private suspend fun send(allow404: Boolean = false, request: suspend () -> HttpResponse): HttpResponse {
        val response = try {
            request()
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw ApiException.Network(e, timedOut = e is HttpRequestTimeoutException)
        }
        val status = response.status.value
        when {
            status == 426 -> throw ApiException.ProtocolUnsupported()
            status == 401 || status == 403 -> throw ApiException.Unauthorized("HTTP $status")
            status in 300..399 -> throw ApiException.Unauthorized("Weiterleitung zu ${response.headers["Location"] ?: "Login"}")
            status == 404 && allow404 -> Unit
            !response.status.isSuccess() -> throw ApiException.Http(status, response.bodyAsText())
        }
        return response
    }
}

/**
 * What a failed event stream means: [status] null (no answer) or a [cause] while reading (the 200 had come) is the
 * connection; a 200 without cause is a page that is no event stream (Cloudflare's login).
 */
internal fun eventsFailure(status: Int?, error: Throwable, cause: Throwable?): ApiException = when {
    status == null || cause != null -> ApiException.Network(error, timedOut = cause is HttpRequestTimeoutException)
    status == 401 || status == 403 || status in 300..399 -> ApiException.Unauthorized("HTTP $status")
    status == 426 -> ApiException.ProtocolUnsupported()
    status == 200 -> ApiException.Unauthorized("Antwort ist kein Ereignisstrom (Cloudflare-Login?)")
    else -> ApiException.Http(status, "")
}
