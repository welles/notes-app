package dev.welles.notes.feature.ideas.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * The idea's pictogram (SVG drawn by the server) at [size]. Takes that space also while there is none or it cannot be
 * shown, so titles line up.
 */
@Composable
expect fun IdeaSymbol(icon: String?, size: Dp, modifier: Modifier = Modifier)
