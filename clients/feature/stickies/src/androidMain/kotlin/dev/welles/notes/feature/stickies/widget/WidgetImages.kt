package dev.welles.notes.feature.stickies.widget

import android.graphics.Bitmap
import dev.welles.notes.core.model.Markdown
import dev.welles.notes.core.sync.ImageLoader
import dev.welles.notes.core.ui.ImageCodec
import dev.welles.notes.feature.stickies.data.Sticky
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * The first image of each sticky, as small bitmaps for the widgets: everything a widget shows travels to the launcher
 * in one transaction (about 1 MB), so they stay small and few.
 */
internal object WidgetImages : KoinComponent {
    /** Longest edge of the image in the single sticky widget. */
    const val SINGLE_EDGE_PX = 360

    /** Longest edge of a preview in the list widgets, and how many of them at most. */
    const val THUMBNAIL_EDGE_PX = 112
    const val MAX_THUMBNAILS = 8

    private val loader: ImageLoader? by lazy { getKoin().getOrNull() }

    /**
     * The first image of [text]: what this device has right away, then (if it was missing) once it is downloaded.
     * Emits nothing more after the first value when there is nothing to download.
     */
    fun first(text: String, edgePx: Int): Flow<Bitmap?> = flow {
        val url = Markdown.images(text).firstOrNull()?.url
        if (url == null) {
            emit(null)
            return@flow
        }
        val local = loader?.cached(url)
        emit(local?.let { decode(it, edgePx) })
        if (local == null) loader?.load(url)?.let { emit(decode(it, edgePx)) }
    }

    /** Previews of the first [MAX_THUMBNAILS] stickies with an image, by sticky id; first local ones, then downloaded. */
    fun thumbnails(stickies: List<Sticky>): Flow<Map<String, Bitmap>> = flow {
        val wanted = stickies.mapNotNull { s -> Markdown.images(s.text).firstOrNull()?.let { s.id to it.url } }.take(MAX_THUMBNAILS)
        val result = mutableMapOf<String, Bitmap>()
        val missing = mutableListOf<Pair<String, String>>()
        for ((id, url) in wanted) {
            val bytes = loader?.cached(url)
            if (bytes == null) missing += id to url else decode(bytes, THUMBNAIL_EDGE_PX)?.let { result[id] = it }
        }
        emit(result.toMap())
        if (missing.isEmpty()) return@flow
        for ((id, url) in missing) loader?.load(url)?.let { bytes -> decode(bytes, THUMBNAIL_EDGE_PX)?.let { result[id] = it } }
        emit(result.toMap())
    }

    private suspend fun decode(bytes: ByteArray, edgePx: Int): Bitmap? =
        withContext(Dispatchers.Default) { ImageCodec.decodeBitmap(bytes, edgePx, edgePx) }
}
