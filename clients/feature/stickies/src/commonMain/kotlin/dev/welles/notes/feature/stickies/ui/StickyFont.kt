package dev.welles.notes.feature.stickies.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily

/** Font of the text on stickies (desktop: set in the settings, "Sticky-Schrift"); null → the app's text font. */
val LocalStickyFont = compositionLocalOf<FontFamily?> { null }

/** This style in the sticky font, if one is set. Code keeps the monospace font. */
@Composable
@ReadOnlyComposable
fun TextStyle.inStickyFont(): TextStyle = LocalStickyFont.current?.let { copy(fontFamily = it) } ?: this
