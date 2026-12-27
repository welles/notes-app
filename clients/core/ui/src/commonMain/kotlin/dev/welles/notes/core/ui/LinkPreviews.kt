package dev.welles.notes.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.model.LinkPreview
import dev.welles.notes.core.model.Markdown
import dev.welles.notes.core.sync.ImageLoader
import dev.welles.notes.core.sync.LinkPreviewLoader
import dev.welles.notes.core.sync.SyncController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.getKoin

/**
 * Cards for the first [max] web links of [text] that stand alone in a line; nothing for a page without a preview or as
 * long as none is there. [compact]: small, without description. [only]: no links but these.
 */
@Composable
fun LinkPreviews(text: String, modifier: Modifier = Modifier, max: Int = 3, compact: Boolean = false, only: Set<String>? = null) {
    val previews = rememberPreviews(text, max, only, typingDelayMillis = 0)
    if (previews.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        previews.forEach { key(it.url) { LinkPreviewCard(it, compact, Modifier.fillMaxWidth()) } }
    }
}

/** [LinkPreviews] of an editor: small cards side by side, so the text keeps its room above the keyboard. */
@Composable
fun LinkPreviewRow(text: String, modifier: Modifier = Modifier) {
    val previews = rememberPreviews(text, max = 3, only = null, typingDelayMillis = 1000)
    if (previews.isEmpty()) return
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        previews.forEach { key(it.url) { LinkPreviewCard(it, compact = true, Modifier.width(260.dp)) } }
    }
}

/** [typingDelayMillis]: how long a changed text must rest, so an address still being typed is not fetched. */
@Composable
private fun rememberPreviews(text: String, max: Int, only: Set<String>?, typingDelayMillis: Long): List<LinkPreview> {
    val urls = remember(text, max, only) { Markdown.previewLinks(text).filter { only == null || it in only }.take(max) }
    val loader: LinkPreviewLoader? = getKoin().getOrNull()
    val sync: SyncController? = getKoin().getOrNull()
    val found = remember { mutableStateMapOf<String, LinkPreview>() }
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(urls, loader) {
        if (opened) delay(typingDelayMillis)
        opened = true
        if (loader == null) return@LaunchedEffect
        for (url in urls) if (url !in found) launch {
            // At once what the device has; an old one is replaced when the server answers.
            loader.stored(url)?.let { found[url] = it }
            suspend fun attempt(): Boolean = loader.load(url)?.also { found[url] = it } != null
            // Offline: maybe after one of the next syncs.
            if (!attempt()) sync?.state?.map { it.lastSync }?.distinctUntilChanged()?.drop(1)?.first { attempt() }
        }
    }
    return urls.mapNotNull { found[it] ?: loader?.known(it) }
}

@Composable
private fun LinkPreviewCard(preview: LinkPreview, compact: Boolean, modifier: Modifier) {
    val uri = LocalUriHandler.current
    val ink = LocalContentColor.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.clip(shape).border(BorderStroke(1.dp, ink.copy(alpha = .22f)), shape)
            .clickable(role = Role.Button, onClickLabel = "Link öffnen") { runCatching { uri.openUri(preview.url) } }
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // One that cannot be loaded leaves no gap.
        var missing by remember(preview.image) { mutableStateOf(false) }
        val images: ImageLoader? = getKoin().getOrNull()
        val sync: SyncController? = getKoin().getOrNull()
        if (missing) LaunchedEffect(preview.image) {
            val image = preview.image ?: return@LaunchedEffect
            // Here, but no image this device can show.
            if (images == null || images.cached(image) != null) return@LaunchedEffect
            // Offline: maybe after one of the next syncs.
            sync?.state?.map { it.lastSync }?.distinctUntilChanged()?.drop(1)?.first { images.load(image) != null }?.let { missing = false }
        }
        if (preview.image != null && !missing)
            NotesImage(preview.image!!, "", Modifier.size(if (compact) 48.dp else 72.dp), crop = true, onMissing = { missing = true })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                preview.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ink,
                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
            )
            if (!compact) preview.description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = .8f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(preview.site, style = MaterialTheme.typography.labelSmall, color = ink.copy(alpha = .7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
