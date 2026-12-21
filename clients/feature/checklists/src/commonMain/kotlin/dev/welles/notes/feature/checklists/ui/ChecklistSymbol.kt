package dev.welles.notes.feature.checklists.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * An icon drawn by the server (SVG) at [size]. Takes that space also while there is none or it cannot be shown, so
 * titles line up.
 */
@Composable
expect fun ChecklistSymbol(icon: String?, size: Dp, modifier: Modifier = Modifier)
