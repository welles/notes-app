package dev.welles.notes.feature.shopping

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.util.LruCache
import com.caverock.androidsvg.SVG

/**
 * Product icons (SVG from the server) as bitmaps, for the app and the widget. The server only syncs sanitised icons;
 * anything that still cannot be drawn gives null, and the emoji is shown instead.
 */
object SvgIcons {
    /** Larger than any icon the server accepts (8 KB): not worth parsing. */
    private const val MAX_CHARS = 16 * 1024

    private val cache = object : LruCache<Pair<String, Int>, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: Pair<String, Int>, value: Bitmap) = value.allocationByteCount
    }

    /** Icons that could not be drawn, so they are not tried again on every frame. */
    private val failed = LruCache<Pair<String, Int>, Boolean>(64)

    fun cached(svg: String, sizePx: Int): Bitmap? = cache.get(svg to sizePx)

    /** [svg] as a square bitmap of [sizePx]; blocking, call it off the main thread. */
    fun render(svg: String, sizePx: Int): Bitmap? {
        val key = svg to sizePx
        cache.get(key)?.let { return it }
        if (sizePx <= 0 || sizePx > 1024 || svg.length > MAX_CHARS || failed.get(key) != null) return null
        val bitmap = try {
            val doc = SVG.getFromString(svg)
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also {
                doc.renderToCanvas(Canvas(it), RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat()))
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null // one icon must not take the app down: the emoji will do
        } catch (e: StackOverflowError) {
            null // deeply nested groups
        }
        if (bitmap == null) failed.put(key, true) else cache.put(key, bitmap)
        return bitmap
    }
}
