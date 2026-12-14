package dev.welles.notes.core.sync

import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement

/**
 * Online calls of a module to its own endpoints (outside the sync), over the connection the app is set up with.
 * Throws [NotConnected] without one and [ApiException] when the server cannot be reached.
 */
class ServerCalls(private val credentials: CredentialStore, private val apiFactory: (ServerConfig) -> NotesApi) {
    class NotConnected : Exception("Nicht verbunden")

    private val lock = Mutex()
    private var api: Pair<ServerConfig, NotesApi>? = null

    /** The JSON at [path] (e.g. `/api/ideas/<id>/revisions`); null when not found. */
    suspend fun getJson(path: String): JsonElement? = api().getJson(path)

    /** POST to [path]; false when not found. */
    suspend fun post(path: String): Boolean = api().post(path)

    /** POST [body] as JSON to [path]: the answer ([kotlinx.serialization.json.JsonNull] for none), null when not found. */
    suspend fun postJson(path: String, body: JsonElement, timeoutMillis: Long = 60_000): JsonElement? = api().postJson(path, body, timeoutMillis)

    /** See [NotesApi.postEvents]; [NotConnected] (thrown when collected) without a server. */
    fun postEvents(path: String, body: JsonElement, timeoutMillis: Long = 300_000): kotlinx.coroutines.flow.Flow<Pair<String, String>> =
        kotlinx.coroutines.flow.flow { emitAll(api().postEvents(path, body, timeoutMillis)) }

    private suspend fun api(): NotesApi {
        val config = credentials.load() ?: throw NotConnected()
        return lock.withLock { api?.takeIf { it.first == config }?.second ?: apiFactory(config).also { api = config to it } }
    }
}
