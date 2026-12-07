package dev.welles.notes.feature.shopping.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * The product's icon (SVG drawn by the server) at [size]. Takes that space also while there is none or it cannot be
 * shown, so names line up.
 */
@Composable
expect fun ProductSymbol(icon: String?, size: Dp, modifier: Modifier = Modifier)
