package dev.welles.notes.core.sync

import dev.welles.notes.core.model.LinkPreview
import dev.welles.notes.core.model.NotesJson
import io.ktor.http.encodeURLParameter
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

/**
 * The preview cards of web links. The server reads the pages; what it found stays on this device (in the [ImageStore]'s
 * cache of things from the web), so cards show offline too. After [KEEP] the server is asked again.
 */
class LinkPreviewLoader(private val store: ImageStore, private val server: ServerCalls, private val clock: Clock = Clock.System) {
    @Serializable
    private data class Stored(val preview: LinkPreview, val fetchedAt: Long)

    private val found = MutableStateFlow<Map<String, Stored>>(emptyMap())
    private val missing = MutableStateFlow<Map<String, Instant>>(emptyMap())

    /** The preview of [url] if this run has shown it already. */
    fun known(url: String): LinkPreview? = found.value[url]?.preview

    /** The preview of [url] this device has, however old (no network). */
    suspend fun stored(url: String): LinkPreview? = read(url)?.preview

    /** The preview of [url], from the server if this device has none or an old one; null when there is none now. */
    suspend fun load(url: String): LinkPreview? {
        val stored = read(url)
        if (stored != null && clock.now() - Instant.fromEpochMilliseconds(stored.fetchedAt) < KEEP) return stored.preview
        // The server remembers it itself; this only saves asking on every look.
        if (missing.value[url]?.let { clock.now() - it < 5.minutes } == true) return stored?.preview
        return try {
            val json = server.getJson("/api/link-preview?url=${url.encodeURLParameter()}")
            if (json == null) {
                missing.update { it + (url to clock.now()) }
                return stored?.preview
            }
            val fresh = Stored(NotesJson.decodeFromJsonElement(LinkPreview.serializer(), json), clock.now().toEpochMilliseconds())
            found.update { it + (url to fresh) }
            store.putExternal(key(url), NotesJson.encodeToString(Stored.serializer(), fresh).encodeToByteArray())
            fresh.preview
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            stored?.preview // offline, not connected …: asked again next time
        }
    }

    private suspend fun read(url: String): Stored? = found.value[url]
        ?: store.readExternal(key(url))?.let { runCatching { NotesJson.decodeFromString(Stored.serializer(), it.decodeToString()) }.getOrNull() }
            ?.also { s -> found.update { it + (url to s) } }

    private fun key(url: String) = "preview-" + sha256Hex(url.encodeToByteArray())

    private companion object {
        val KEEP = 7.days
    }
}
