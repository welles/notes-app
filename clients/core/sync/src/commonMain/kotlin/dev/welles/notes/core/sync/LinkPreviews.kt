package dev.welles.notes.core.sync

import dev.welles.notes.core.model.LinkPreview
import dev.welles.notes.core.model.NotesJson
import io.ktor.http.encodeURLParameter
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The preview cards of web links. The server reads the pages; what it found stays on this device (in the [ImageStore]'s
 * cache of things from the web), so cards show offline too.
 */
class LinkPreviewLoader(private val store: ImageStore, private val server: ServerCalls, private val time: TimeSource = TimeSource.Monotonic) {
    private val found = MutableStateFlow<Map<String, LinkPreview>>(emptyMap())
    private val missing = MutableStateFlow<Map<String, TimeMark>>(emptyMap())

    /** The preview of [url] if this run has shown it already. */
    fun known(url: String): LinkPreview? = found.value[url]

    /** The preview of [url]; null when the page has none or the server cannot be reached now. */
    suspend fun load(url: String): LinkPreview? {
        known(url)?.let { return it }
        val key = "preview-" + sha256Hex(url.encodeToByteArray())
        val stored = store.readExternal(key)?.let { runCatching { NotesJson.decodeFromString(LinkPreview.serializer(), it.decodeToString()) }.getOrNull() }
        if (stored != null) return stored.also(::remember)
        // As long as the server remembers it itself.
        if (missing.value[url]?.let { it.elapsedNow() < 1.hours } == true) return null
        return try {
            val json = server.getJson("/api/link-preview?url=${url.encodeURLParameter()}")
            if (json == null) {
                missing.update { it + (url to time.markNow()) }
                return null
            }
            val preview = NotesJson.decodeFromJsonElement(LinkPreview.serializer(), json)
            store.putExternal(key, NotesJson.encodeToString(LinkPreview.serializer(), preview).encodeToByteArray())
            preview.also(::remember)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // offline, not connected …: asked again next time
        }
    }

    private fun remember(preview: LinkPreview) = found.update { it + (preview.url to preview) }
}
