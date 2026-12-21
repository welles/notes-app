package dev.welles.notes.feature.checklists.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import org.jetbrains.skia.Data
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM
import org.jetbrains.skia.svg.SVGLength
import org.jetbrains.skia.svg.SVGLengthUnit

@Composable
actual fun ChecklistSymbol(icon: String?, size: Dp, modifier: Modifier) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val image = remember(icon, px) { icon?.let { render(it, px) } }
    if (image != null) Image(image, contentDescription = null, modifier = modifier.size(size)) else Spacer(modifier.size(size))
}

/** The SVG scaled into a square of [px] (by its viewBox); null if it cannot be drawn. */
private fun render(svg: String, px: Int): ImageBitmap? = runCatching {
    if (px <= 0 || px > 1024 || svg.length > 16 * 1024) return null
    val dom = SVGDOM(Data.makeFromBytes(svg.encodeToByteArray()))
    dom.root?.apply {
        width = SVGLength(100f, SVGLengthUnit.PERCENTAGE)
        height = SVGLength(100f, SVGLengthUnit.PERCENTAGE)
    }
    dom.setContainerSize(px.toFloat(), px.toFloat())
    val surface = Surface.makeRasterN32Premul(px, px)
    dom.render(surface.canvas)
    surface.makeImageSnapshot().toComposeImageBitmap()
}.getOrNull()
