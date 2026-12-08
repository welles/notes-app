package dev.welles.notes.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.model.Markdown
import dev.welles.notes.core.sync.ImageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.getKoin

/** Picks images for an editor: from the files / the gallery, or a new photo where there is a camera. */
interface ImagePicker {
    val canTakePhoto: Boolean
    fun pick()
    fun takePhoto()
}

/** [onImages] gets the bytes of the images picked or photographed. */
@Composable
expect fun rememberImagePicker(onImages: (List<ByteArray>) -> Unit): ImagePicker

/** Images pasted into (or, on Android, sent by the keyboard to) the text field go to [onImages] instead of the text. */
expect fun Modifier.pasteImages(onImages: (List<ByteArray>) -> Unit): Modifier

/** Images of a Markdown editor: [picker] for its tool buttons, [paste] for [pasteImages]. */
class ImageInsertion(val picker: ImagePicker, val paste: (List<ByteArray>) -> Unit)

/**
 * Inserts images into the editor's [value] at the cursor, each on its own line, once they are encoded and stored for
 * upload. [onFailed] when none of them could be used.
 */
@Composable
fun rememberImageInsertion(value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit, onFailed: () -> Unit): ImageInsertion {
    val store: ImageStore? = getKoin().getOrNull()
    val scope = rememberCoroutineScope()
    val current = rememberUpdatedState(value)
    val change = rememberUpdatedState(onValueChange)
    val failed = rememberUpdatedState(onFailed)
    val insert: (List<ByteArray>) -> Unit = { images ->
        scope.launch {
            val markdown = try {
                store?.addImages(images)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (markdown == null) failed.value() else change.value(current.value.withBlock(markdown))
        }
    }
    val picker = rememberImagePicker(insert)
    return ImageInsertion(picker, insert)
}

/** [block] inserted in place of the selection, on lines of its own; the cursor after it. */
fun TextFieldValue.withBlock(block: String): TextFieldValue {
    val before = text.substring(0, selection.min)
    val after = text.substring(selection.max)
    val lead = if (before.isEmpty() || before.endsWith('\n')) "" else "\n"
    val trail = if (after.startsWith('\n')) "" else "\n"
    val inserted = lead + block + trail
    return TextFieldValue(before + inserted + after, TextRange(before.length + inserted.length))
}

/** "Bild einfügen": picks right away, or, where there is a camera, offers the gallery and a new photo. */
@Composable
fun ImageButton(picker: ImagePicker, tint: Color = LocalContentColor.current) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolButton(Icons.Outlined.Image, "Bild einfügen", { if (picker.canTakePhoto) open = true else picker.pick() }, tint = tint)
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text("Aus der Galerie") }, leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, null) }, onClick = { open = false; picker.pick() })
            DropdownMenuItem(text = { Text("Foto aufnehmen") }, leadingIcon = { Icon(Icons.Outlined.PhotoCamera, null) }, onClick = { open = false; picker.takePhoto() })
        }
    }
}

/** Small previews of the images in [text]; a click hands over the image (e.g. to put the cursor there). */
@Composable
fun ImageThumbnails(text: String, onClick: (Markdown.Image) -> Unit, modifier: Modifier = Modifier) {
    val images = remember(text) { Markdown.images(text) }
    if (images.isEmpty()) return
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        images.forEachIndexed { i, image ->
            key(i, image.url) {
                NotesImage(
                    image.url, image.alt,
                    Modifier.size(56.dp).clickable(onClickLabel = "Zum Bild") { onClick(image) },
                    crop = true,
                )
            }
        }
    }
}
