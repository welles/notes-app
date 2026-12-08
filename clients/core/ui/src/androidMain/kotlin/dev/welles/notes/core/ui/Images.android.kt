package dev.welles.notes.core.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

actual object ImageCodec {
    actual fun decode(bytes: ByteArray, maxWidthPx: Int): ImageBitmap? = decodeBitmap(bytes, maxWidthPx, Int.MAX_VALUE)?.asImageBitmap()

    actual fun encodeForUpload(bytes: ByteArray): EncodedImage? {
        if (bytes.size >= 6 && bytes.decodeToString(0, 4) == "GIF8") return EncodedImage(bytes, "gif")
        val bitmap = decodeBitmap(bytes, MAX_IMAGE_EDGE, MAX_IMAGE_EDGE) ?: return null
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, out)) return null
        return EncodedImage(out.toByteArray(), "webp")
    }

    /**
     * [bytes] as a software bitmap (usable in widgets too) of at most [maxWidth] × [maxHeight], orientation applied;
     * null if they are no image (or too large to decode).
     */
    fun decodeBitmap(bytes: ByteArray, maxWidth: Int, maxHeight: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val f = min(1.0, min(maxWidth.toDouble() / w, maxHeight.toDouble() / h))
            if (f < 1.0) decoder.setTargetSize(max(1, (w * f).roundToInt()), max(1, (h * f).roundToInt()))
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}
