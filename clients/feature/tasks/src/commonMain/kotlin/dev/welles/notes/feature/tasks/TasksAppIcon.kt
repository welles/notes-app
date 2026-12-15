package dev.welles.notes.feature.tasks

import androidx.compose.ui.graphics.Color
import dev.welles.notes.core.ui.AppIconLayer
import dev.welles.notes.core.ui.appIcon

/** The launcher artwork (tasksApp `ic_launcher_foreground.xml`): a check mark. */
val TasksAppIcon = appIcon(
    "Aufgaben",
    AppIconLayer("M34,56 L48,70 L75,40", stroke = Color(0xFF3949AB), strokeWidth = 10f),
)
