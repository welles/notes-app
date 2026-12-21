package dev.welles.notes.feature.checklists

import androidx.compose.ui.graphics.Color
import dev.welles.notes.core.ui.AppIconLayer
import dev.welles.notes.core.ui.appIcon

/**
 * The launcher artwork (checklistsApp `ic_launcher_foreground.xml`): an orange clipboard with two ticked lines in white.
 * Same shapes as `ChecklistsModule.AppIcon` on the server.
 */
val ChecklistsAppIcon = appIcon(
    "Checklisten",
    AppIconLayer("M41,33 h26 a6,6 0 0,1 6,6 v35 a6,6 0 0,1 -6,6 h-26 a6,6 0 0,1 -6,-6 v-35 a6,6 0 0,1 6,-6 Z", fill = Color(0xFFEF6C00)),
    AppIconLayer("M48,28 h12 a3,3 0 0,1 3,3 v4 a3,3 0 0,1 -3,3 h-12 a3,3 0 0,1 -3,-3 v-4 a3,3 0 0,1 3,-3 Z", fill = Color(0xFFBF5000)),
    AppIconLayer("M42,51 l4,4 l7,-8 M42,67 l4,4 l7,-8 M58,52 h8 M58,68 h8", stroke = Color.White, strokeWidth = 4.5f),
)
