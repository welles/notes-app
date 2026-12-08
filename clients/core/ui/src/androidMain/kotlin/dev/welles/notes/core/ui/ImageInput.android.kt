package dev.welles.notes.core.ui

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Larger files are not read at all (a photo straight from a camera is far smaller). */
private const val MAX_INPUT_BYTES = 64 * 1024 * 1024

/** Photos of the camera wait here (cache, shared through the app's FileProvider) until they are encoded. */
private fun cameraDir(context: Context) = File(context.cacheDir, "camera").apply { mkdirs() }

/** Photos left behind (the app was ended while the camera was open): gone after an hour. */
private fun clearOldPhotos(dir: File) {
    val before = System.currentTimeMillis() - 60 * 60 * 1000
    dir.listFiles()?.filter { it.lastModified() < before }?.forEach { it.delete() }
}

@Composable
actual fun rememberImagePicker(onImages: (List<ByteArray>) -> Unit): ImagePicker {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val callback = rememberUpdatedState(onImages)
    fun deliver(uris: List<Uri>, after: () -> Unit = {}) {
        if (uris.isEmpty()) return after()
        scope.launch {
            val images = withContext(Dispatchers.IO) { uris.mapNotNull { readUri(context, it) } }
            after()
            if (images.isNotEmpty()) callback.value(images)
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { deliver(it) }
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = photo?.let { File(it) }
        photo = null
        if (file == null) return@rememberLauncherForActivityResult
        if (taken) deliver(listOf(Uri.fromFile(file))) { file.delete() } else file.delete()
    }
    return remember(gallery, camera) {
        object : ImagePicker {
            override val canTakePhoto = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
            override fun pick() = gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            override fun takePhoto() {
                val dir = cameraDir(context).also(::clearOldPhotos)
                val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
                photo = file.path
                camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.images", file))
            }
        }
    }
}

private fun readUri(context: Context, uri: Uri): ByteArray? = runCatching {
    val stream = if (uri.scheme == "file") File(uri.path!!).inputStream() else context.contentResolver.openInputStream(uri)
    stream?.use { it.readNBytes(MAX_INPUT_BYTES + 1) }?.takeIf { it.size <= MAX_INPUT_BYTES }
}.getOrNull()

@OptIn(ExperimentalFoundationApi::class)
actual fun Modifier.pasteImages(onImages: (List<ByteArray>) -> Unit): Modifier = composed {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val callback = rememberUpdatedState(onImages)
    contentReceiver { content ->
        if (!content.hasMediaType(MediaType.Image)) return@contentReceiver content
        val uris = mutableListOf<Uri>()
        val rest = content.consume { item ->
            val uri = item.uri
            val image = uri != null && context.contentResolver.getType(uri)?.startsWith("image/") == true
            if (image) uris += uri
            image
        }
        if (uris.isNotEmpty()) scope.launch {
            val images = withContext(Dispatchers.IO) { uris.mapNotNull { readUri(context, it) } }
            if (images.isNotEmpty()) callback.value(images)
        }
        rest
    }
}
