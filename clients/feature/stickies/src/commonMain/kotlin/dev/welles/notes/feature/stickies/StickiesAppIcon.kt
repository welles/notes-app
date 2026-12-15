package dev.welles.notes.feature.stickies

import androidx.compose.ui.graphics.Color
import dev.welles.notes.core.ui.AppIconLayer
import dev.welles.notes.core.ui.appIcon

/** The launcher artwork (androidApp `ic_launcher_foreground.xml`): a sticky note with a folded corner. */
val StickiesAppIcon = appIcon(
    "Stickies",
    AppIconLayer("M32,30h44a4,4 0,0 1,4 4v28L62,80H32a4,4 0,0 1,-4 -4V34a4,4 0,0 1,4 -4z", fill = Color(0xFFFFD54F)),
    AppIconLayer("M80,62H66a4,4 0,0 0,-4 4v14z", fill = Color(0xFFF9A825)),
    AppIconLayer("M38,44h32M38,54h32M38,64h16", stroke = Color(0xFF6D4C00), strokeWidth = 4f),
)
