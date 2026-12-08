package dev.welles.notes.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Larger files are not read at all (a photo straight from a camera is far smaller). */
private const val MAX_INPUT_BYTES = 64L * 1024 * 1024

private val IMAGE_FILES = Regex(".*\\.(png|jpe?g|webp|gif|bmp)$", RegexOption.IGNORE_CASE)

@Composable
actual fun rememberImagePicker(onImages: (List<ByteArray>) -> Unit): ImagePicker {
    val scope = rememberCoroutineScope()
    val callback = rememberUpdatedState(onImages)
    return remember {
        object : ImagePicker {
            override val canTakePhoto = false
            override fun takePhoto() = Unit
            override fun pick() {
                val dialog = FileDialog(null as Frame?, "Bild einfügen", FileDialog.LOAD).apply {
                    isMultipleMode = true
                    setFilenameFilter { _, name -> IMAGE_FILES.matches(name) }
                    isVisible = true
                }
                val files = dialog.files.toList()
                if (files.isEmpty()) return
                scope.launch {
                    val images = withContext(Dispatchers.IO) { files.mapNotNull { readImageFile(it) } }
                    if (images.isNotEmpty()) callback.value(images)
                }
            }
        }
    }
}

private fun readImageFile(file: File): ByteArray? =
    if (!file.isFile || file.length() > MAX_INPUT_BYTES) null else runCatching { file.readBytes() }.getOrNull()

actual fun Modifier.pasteImages(onImages: (List<ByteArray>) -> Unit): Modifier = composed {
    val scope = rememberCoroutineScope()
    onPreviewKeyEvent { e ->
        val paste = e.type == KeyEventType.KeyDown && ((e.isCtrlPressed && e.key == Key.V) || (e.isShiftPressed && e.key == Key.Insert))
        if (!paste) return@onPreviewKeyEvent false
        // Only the cheap look at the clipboard here (on the UI thread); reading and converting happens in the background.
        val read = clipboardImages() ?: return@onPreviewKeyEvent false
        scope.launch { withContext(Dispatchers.IO) { runCatching { read() }.getOrNull() }?.takeIf { it.isNotEmpty() }?.let(onImages) }
        true
    }
}

/**
 * How to read the images on the clipboard (image files, or a copied image that is not also text), null when it holds
 * none: then it is pasted as text.
 */
internal fun clipboardImages(): (() -> List<ByteArray>)? = runCatching {
    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
    when {
        clipboard.isDataFlavorAvailable(DataFlavor.javaFileListFlavor) -> {
            @Suppress("UNCHECKED_CAST")
            val files = (clipboard.getData(DataFlavor.javaFileListFlavor) as List<File>).filter { IMAGE_FILES.matches(it.name) }
            if (files.isEmpty()) null else ({ files.mapNotNull { readImageFile(it) } })
        }
        // Office and browsers put a picture of copied text next to the text: then the text is meant.
        clipboard.isDataFlavorAvailable(DataFlavor.imageFlavor) && !clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor) -> {
            val image = clipboard.getData(DataFlavor.imageFlavor) as java.awt.Image
            ({ listOf(png(image)) })
        }
        else -> null
    }
}.getOrNull()

private fun png(image: java.awt.Image): ByteArray {
    val buffered = image as? BufferedImage ?: BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_ARGB).also {
        it.createGraphics().apply { drawImage(image, 0, 0, null); dispose() }
    }
    return ByteArrayOutputStream().also { ImageIO.write(buffered, "png", it) }.toByteArray()
}
