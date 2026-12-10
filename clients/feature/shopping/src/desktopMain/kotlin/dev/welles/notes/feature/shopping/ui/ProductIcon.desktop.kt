package dev.welles.notes.feature.shopping.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/** The desktop has no shopping app (only tests): the space only. */
@Composable
internal actual fun ProductIcon(icon: String?, size: Dp, modifier: Modifier) = Spacer(modifier.size(size))
