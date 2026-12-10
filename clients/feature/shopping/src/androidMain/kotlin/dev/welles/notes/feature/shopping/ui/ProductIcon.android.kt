package dev.welles.notes.feature.shopping.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import dev.welles.notes.feature.shopping.SvgIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal actual fun ProductIcon(icon: String?, size: Dp, modifier: Modifier) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    // Per icon and size (a cleared icon must not leave the old picture behind); rendered off the main thread and
    // cached, so a list scrolls without drawing SVG again.
    var bitmap by remember(icon, px) { mutableStateOf<ImageBitmap?>(icon?.let { SvgIcons.cached(it, px) }?.asImageBitmap()) }
    LaunchedEffect(icon, px) {
        if (icon != null && bitmap == null) bitmap = withContext(Dispatchers.Default) { SvgIcons.render(icon, px) }?.asImageBitmap()
    }
    val image = bitmap
    if (image != null) Image(image, contentDescription = null, modifier = modifier.size(size)) else Spacer(modifier.size(size))
}
