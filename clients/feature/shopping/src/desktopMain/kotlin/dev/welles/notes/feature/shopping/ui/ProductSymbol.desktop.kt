package dev.welles.notes.feature.shopping.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/** The desktop has no shopping app (only tests): the emoji is enough. */
@Composable
actual fun ProductSymbol(icon: String?, emoji: String?, size: Dp, modifier: Modifier) {
    if (emoji != null) Text(emoji, modifier)
}
