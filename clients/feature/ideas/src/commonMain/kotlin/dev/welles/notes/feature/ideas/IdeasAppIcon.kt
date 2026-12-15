package dev.welles.notes.feature.ideas

import androidx.compose.ui.graphics.Color
import dev.welles.notes.core.ui.AppIconLayer
import dev.welles.notes.core.ui.appIcon

/** The launcher artwork (ideasApp `ic_launcher_foreground.xml`): a thought bubble with a spark cut out. */
val IdeasAppIcon = appIcon(
    "Ideen",
    AppIconLayer(
        "M43.68,63.89 A12.9,12.9 0 0,1 43.56,38.09 A12.9,12.9 0 0,1 68.62,42.69 A11.18,11.18 0 0,1 64.01,64.56 A11.18,11.18 0 0,1 43.68,63.89 Z " +
            "M54,40.67 C52.39,48.84 51.42,49.81 43.25,51.42 C51.42,53.03 52.39,54 54,62.17 C55.61,54 56.58,53.03 64.75,51.42 C56.58,49.81 55.61,48.84 54,40.67 Z",
        fill = Color(0xFF8E24AA), evenOdd = true,
    ),
    AppIconLayer(
        "M34.65,69.91 a3.87,3.87 0 1,0 7.74,0 a3.87,3.87 0 1,0 -7.74,0 Z M30.78,75.93 a2.58,2.58 0 1,0 5.16,0 a2.58,2.58 0 1,0 -5.16,0 Z",
        fill = Color(0xFF8E24AA),
    ),
)
