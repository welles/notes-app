package dev.welles.notes.feature.shopping.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import dev.welles.notes.core.ui.pending
import dev.welles.notes.core.ui.serverHas
import dev.welles.notes.feature.shopping.ShoppingList

/**
 * The product's icon (SVG drawn by the server) at [size]. Takes that space also while there is none or it cannot be
 * shown, so names line up. [drawing]: the server draws one for this product (it is on the list, as the server only
 * draws for those); without one yet and while the server draws icons, a placeholder breathes there meanwhile.
 */
@Composable
fun ProductSymbol(icon: String?, size: Dp, drawing: Boolean = false, modifier: Modifier = Modifier) {
    if (icon == null && drawing && serverDrawsIcons()) IconPlaceholder(size, modifier) else ProductIcon(icon, size, modifier)
}

/** Where an icon is still being drawn: a rounded field in the surface colour that breathes like other pending things. */
@Composable
fun IconPlaceholder(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).pending(true).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(28)))
}

/** The icon itself, or its space when there is none or it cannot be shown. */
@Composable
internal expect fun ProductIcon(icon: String?, size: Dp, modifier: Modifier)

/** Whether the server draws product icons (capability [ShoppingList.CAPABILITY_ICONS]; never synced: assumed). */
@Composable
internal fun serverDrawsIcons(): Boolean = serverHas(ShoppingList.CAPABILITY_ICONS)
