package dev.welles.notes.feature.shopping.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * The product's icon (SVG drawn by the server) at [size], or the [emoji] while there is none, the icon cannot be
 * shown or the platform does not render SVG. Nothing if neither exists.
 */
@Composable
expect fun ProductSymbol(icon: String?, emoji: String?, size: Dp, modifier: Modifier = Modifier)
