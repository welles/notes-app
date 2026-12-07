package dev.welles.notes.feature.tasks.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

/**
 * The task's icon (SVG drawn by the server) at [size]. Takes that space also while there is none or it cannot be
 * shown, so titles line up.
 */
@Composable
expect fun TaskSymbol(icon: String?, size: Dp, modifier: Modifier = Modifier)

/** Colour of a task's box by priority (also in the widget). */
object PriorityColors {
    val P1 = Color(0xFFD93025)
    val P2 = Color(0xFFE8A200)
    val P3 = Color(0xFF1A73E8)
    val None = Color(0xFF8A9096)

    fun of(priority: Int?) = when (priority) {
        1 -> P1
        2 -> P2
        3 -> P3
        else -> None
    }
}
