package dev.welles.notes.feature.shopping

import androidx.compose.ui.graphics.Color
import dev.welles.notes.core.ui.AppIconLayer
import dev.welles.notes.core.ui.appIcon

/** The launcher artwork (shoppingApp `ic_launcher_foreground.xml`): a basket. */
val ShoppingAppIcon = appIcon(
    "Einkauf",
    AppIconLayer("M42,46 L50,30 M66,46 L58,30", stroke = Color(0xFF2E7D32), strokeWidth = 5f),
    AppIconLayer(
        "M28,46h52a3,3 0,0 1,2.9 3.8l-6.6,24A4,4 0,0 1,72.4 77H35.6a4,4 0,0 1,-3.9 -3.2l-6.6,-24A3,3 0,0 1,28 46z",
        fill = Color(0xFF66BB6A),
    ),
    AppIconLayer("M42,56v12M54,56v12M66,56v12", stroke = Color(0xFF1B5E20), strokeWidth = 4f),
)
