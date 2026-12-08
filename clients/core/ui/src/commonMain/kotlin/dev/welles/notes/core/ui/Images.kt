package dev.welles.notes.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.model.ImageRef
import dev.welles.notes.core.model.Markdown
import dev.welles.notes.core.sync.ImageLoader
import dev.welles.notes.core.sync.ImageStore
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.MAX_IMAGE_BYTES
import dev.welles.notes.core.sync.sha256Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.koin.compose.getKoin

/** Longest edge of an image as this device uploads it. */
const val MAX_IMAGE_EDGE = 2000

/** An image as uploaded: its bytes and file type (`webp`, `gif`, …). */
class EncodedImage(val bytes: ByteArray, val extension: String)

/** Platform image work; blocking, called off the main thread. */
expect object ImageCodec {
    /** [bytes] decoded, at most [maxWidthPx] wide (orientation applied); null if they are no image. */
    fun decode(bytes: ByteArray, maxWidthPx: Int): ImageBitmap?

    /**
     * [bytes] of any image as this device uploads it: at most [MAX_IMAGE_EDGE] px, orientation applied, metadata
     * dropped, WebP; a GIF stays as it is (animated). Null if they are no image.
     */
    fun encodeForUpload(bytes: ByteArray): EncodedImage?
}

/** Encodes [images], keeps them for upload and returns the Markdown referring to them; null when none was an image. */
suspend fun ImageStore.addImages(images: List<ByteArray>): String? {
    val refs = images.mapNotNull { bytes ->
        val encoded = withContext(Dispatchers.Default) { runCatching { ImageCodec.encodeForUpload(bytes) }.getOrNull() }
            ?.takeIf { it.bytes.size <= MAX_IMAGE_BYTES } ?: return@mapNotNull null
        val ref = ImageRef(sha256Hex(encoded.bytes), encoded.extension)
        add(ref, encoded.bytes)
        ref
    }
    return refs.takeIf { it.isNotEmpty() }?.joinToString("\n") { "![]($it)" }
}

/**
 * Decoded images of this run, by address and width (most recently used kept); only touched on the main thread.
 */
private object ImageMemory {
    private const val MAX_BYTES = 48L * 1024 * 1024
    private val entries = LinkedHashMap<String, ImageBitmap>()
    private var size = 0L

    fun get(key: String): ImageBitmap? = entries.remove(key)?.also { entries[key] = it }

    fun put(key: String, image: ImageBitmap) {
        entries.remove(key)?.let { size -= it.bytes }
        entries[key] = image
        size += image.bytes
        while (size > MAX_BYTES && entries.size > 1) {
            val oldest = entries.keys.first()
            size -= entries.remove(oldest)!!.bytes
        }
    }

    private val ImageBitmap.bytes get() = width.toLong() * height * 4
}

private sealed interface ImageState {
    data object Loading : ImageState
    data object Missing : ImageState
    class Ready(val image: ImageBitmap) : ImageState
}

/**
 * An image of a note at the full width (at most [maxHeight] high). While it loads a quiet placeholder; when it cannot be
 * loaded its alt text (or "[Bild]").
 */
@Composable
fun NotesImage(url: String, alt: String, modifier: Modifier = Modifier, maxHeight: Dp = 320.dp, crop: Boolean = false) {
    val loader: ImageLoader? = getKoin().getOrNull()
    // An image another device has not uploaded yet may be there after the next sync.
    val sync: SyncController? = getKoin().getOrNull()
    val synced = sync?.state?.collectAsState()?.value?.lastSync
    BoxWithConstraints(if (crop) modifier else modifier.fillMaxWidth()) {
        val width = with(LocalDensity.current) { maxWidth.roundToPx() }
        // Widths in steps, so a few pixels of layout change do not decode again.
        val bucket = ((width + 255) / 256 * 256).coerceIn(256, MAX_IMAGE_EDGE)
        val key = "$bucket|$url"
        val state by produceState<ImageState>(ImageMemory.get(key)?.let { ImageState.Ready(it) } ?: ImageState.Loading, key, loader, synced) {
            if (value is ImageState.Ready) return@produceState
            ImageMemory.get(key)?.let { value = ImageState.Ready(it); return@produceState }
            val bytes = loader?.load(url)
            val image = bytes?.let { withContext(Dispatchers.IO) { runCatching { ImageCodec.decode(it, bucket) }.getOrNull() } }
            value = if (image == null) ImageState.Missing else ImageState.Ready(image).also { ImageMemory.put(key, image) }
        }
        val shape = RoundedCornerShape(6.dp)
        val faint = LocalContentColor.current
        when (val s = state) {
            ImageState.Loading -> Box(
                (if (crop) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(96.dp)).clip(shape).background(faint.copy(alpha = .08f)),
            )
            ImageState.Missing -> if (crop) Box(Modifier.fillMaxSize().clip(shape).background(faint.copy(alpha = .08f))) else Text(
                alt.ifEmpty { "[Bild]" }, style = LocalTextStyle.current.merge(TextStyle(color = faint.copy(alpha = .45f))),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            is ImageState.Ready -> if (crop) androidx.compose.foundation.Image(
                s.image, alt.ifEmpty { null }, Modifier.fillMaxSize().clip(shape), contentScale = ContentScale.Crop,
            ) else androidx.compose.foundation.Image(
                s.image,
                contentDescription = alt.ifEmpty { null },
                contentScale = ContentScale.Fit,
                alignment = androidx.compose.ui.Alignment.TopStart,
                modifier = Modifier.heightIn(max = maxHeight).aspectRatio(s.image.width.toFloat() / s.image.height, matchHeightConstraintsFirst = false)
                    .clip(shape),
            )
        }
    }
}

/** A piece of a note's text: Markdown text or an image on its own line. */
sealed interface MarkdownPart {
    data class Text(val source: String) : MarkdownPart
    data class Image(val url: String, val alt: String) : MarkdownPart
}

/**
 * [text] cut at its images: every image stands on its own, the text around it is parsed on its own. Pieces with nothing
 * to show (blank, only a list marker before the image) are left out.
 */
fun markdownParts(text: String): List<MarkdownPart> {
    val images = Markdown.images(text)
    if (images.isEmpty()) return if (text.isBlank()) emptyList() else listOf(MarkdownPart.Text(text))
    val parts = mutableListOf<MarkdownPart>()
    var from = 0
    fun addText(until: Int) {
        var source = text.substring(from, until)
        // The rest of an image's line, or the line after it.
        source = if (source.startsWith('\n')) source.substring(1) else source.trimStart(' ')
        // A list marker or checkbox right before the image belongs to it.
        val lastBreak = source.lastIndexOf('\n')
        val lastLine = source.substring(lastBreak + 1)
        if (lastLine.isBlank() || onlyMarkers(lastLine)) source = source.substring(0, maxOf(lastBreak, 0))
        source = source.trimEnd()
        if (source.isNotBlank() && !onlyMarkers(source)) parts += MarkdownPart.Text(source)
    }
    for (image in images) {
        addText(image.start)
        parts += MarkdownPart.Image(image.url, image.alt)
        from = image.end
    }
    addText(text.length)
    return parts
}

/** A list item or checkbox without text, e.g. the `- ` in `- ![](…)`. */
private fun onlyMarkers(source: String): Boolean =
    Markdown.parse(source).all { it is Markdown.ListItem && it.inlines.all { n -> n is Markdown.Text && n.text.isBlank() } }

/**
 * A note's Markdown for display: text (markup removed, links clickable) with its images in between. [maxParts] cuts
 * long notes (e.g. on cards); each text piece shows at most [maxLines].
 */
@Composable
fun MarkdownContent(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    maxLines: Int = Int.MAX_VALUE,
    maxParts: Int = Int.MAX_VALUE,
    imageMaxHeight: Dp = 320.dp,
) {
    val parts = remember(text) { markdownParts(text) }
    Column(modifier) {
        parts.take(maxParts).forEachIndexed { i, part ->
            val gap = if (i == 0) Modifier else Modifier.padding(top = 6.dp)
            when (part) {
                is MarkdownPart.Text -> Text(
                    remember(part.source) { markdownAnnotated(part.source) }, gap, style = style, maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
                is MarkdownPart.Image -> NotesImage(part.url, part.alt, gap, imageMaxHeight)
            }
        }
    }
}
