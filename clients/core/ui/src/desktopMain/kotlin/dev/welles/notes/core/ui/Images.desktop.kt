package dev.welles.notes.core.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

actual object ImageCodec {
    actual fun decode(bytes: ByteArray, maxWidthPx: Int): ImageBitmap? =
        oriented(bytes)?.let { scaled(it, maxWidthPx, Int.MAX_VALUE) }?.toComposeImageBitmap()

    actual fun encodeForUpload(bytes: ByteArray): EncodedImage? {
        if (isGif(bytes)) return EncodedImage(bytes, "gif")
        val image = oriented(bytes) ?: return null
        val data = scaled(image, MAX_IMAGE_EDGE, MAX_IMAGE_EDGE).encodeToData(EncodedImageFormat.WEBP, 80) ?: return null
        return EncodedImage(data.bytes, "webp")
    }

    internal fun isGif(bytes: ByteArray) = bytes.size >= 6 && bytes.decodeToString(0, 4) == "GIF8"

    /** Decoded; Skia applies the EXIF orientation of photos itself. */
    private fun oriented(bytes: ByteArray): Image? = runCatching { Image.makeFromEncoded(bytes) }.getOrNull()

    /** At most [maxWidth] × [maxHeight], aspect ratio kept. */
    private fun scaled(image: Image, maxWidth: Int, maxHeight: Int): Image {
        val f = min(1.0, min(maxWidth.toDouble() / image.width, maxHeight.toDouble() / image.height))
        if (f >= 1.0) return image
        val w = max(1, (image.width * f).roundToInt())
        val h = max(1, (image.height * f).roundToInt())
        val surface = Surface.makeRasterN32Premul(w, h)
        surface.canvas.drawImageRect(
            image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()),
            SamplingMode.CATMULL_ROM, null, true,
        )
        return surface.makeImageSnapshot()
    }
}
