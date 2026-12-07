package dev.welles.notes.core.android

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.Color

/** Text of a home screen widget straight on the wallpaper (no surface behind it), whose colour is the only choice. */
enum class WidgetInk(val stored: String, val label: String) {
    Light("light", "Helle Schrift"), Dark("dark", "Dunkle Schrift");

    val color: Color get() = if (this == Light) Color.White else Color(0xFF202124)
    val variant: Color get() = if (this == Light) Color(0xCCFFFFFF) else Color(0xB3202124)

    companion object {
        /** Not chosen yet (placed without configuring it): light text in dark mode, dark text otherwise. */
        fun of(stored: String?, night: Boolean) = entries.firstOrNull { it.stored == stored } ?: if (night) Light else Dark

        fun night(context: Context) =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
}
