package dev.welles.notes.core.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Material You on Android 12+ (dynamic colours), otherwise null → Notes' own scheme. */
@Composable
expect fun dynamicColorSchemeOrNull(dark: Boolean): ColorScheme?

/** Whether the system uses dark mode (desktop: follows the desktop environment where detectable). */
@Composable
expect fun systemDarkMode(): Boolean

/** The desktop's UI font (desktop: as set in the desktop environment), null → Compose's default. */
internal expect val platformSansFamily: FontFamily?

/** Monospace font for code (desktop: the desktop's monospace font). */
expect val monospaceFamily: FontFamily

/** Touch first (Android): pull-to-refresh, long-press drag, 48 dp targets. Desktop: mouse first. */
expect val touchFirst: Boolean

// Design tokens "Rahmen und Papier" (docs/ui.md): a neutral frame, colour only on the paper and the context accent.
private val Light = lightColorScheme(
    primary = Color(0xFF4F5BD5), onPrimary = Color.White,
    primaryContainer = Color(0xFFDFE1FA), onPrimaryContainer = Color(0xFF1D1E24),
    secondary = Color(0xFF5C5F6E), secondaryContainer = Color(0xFFECEDF2), onSecondaryContainer = Color(0xFF1D1E24),
    tertiary = Color(0xFFB26A00),
    background = Color(0xFFF7F7F9), onBackground = Color(0xFF1D1E24),
    surface = Color(0xFFF7F7F9), onSurface = Color(0xFF1D1E24),
    surfaceVariant = Color(0xFFECEDF2), onSurfaceVariant = Color(0xFF5C5F6E),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFECEDF2),
    outline = Color(0xFFC4C7D2), outlineVariant = Color(0xFFD5D7E0),
    error = Color(0xFFC62828),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8C96FF), onPrimary = Color(0xFF1B1C22),
    primaryContainer = Color(0xFF3A4080), onPrimaryContainer = Color(0xFFE6E6EC),
    secondary = Color(0xFFA9ACBA), secondaryContainer = Color(0xFF2F3039), onSecondaryContainer = Color(0xFFE6E6EC),
    tertiary = Color(0xFFFFB74D),
    background = Color(0xFF1B1C22), onBackground = Color(0xFFE6E6EC),
    surface = Color(0xFF1B1C22), onSurface = Color(0xFFE6E6EC),
    surfaceVariant = Color(0xFF2F3039), onSurfaceVariant = Color(0xFFA9ACBA),
    surfaceContainerLowest = Color(0xFF24252D), surfaceContainerLow = Color(0xFF24252D), surfaceContainer = Color(0xFF24252D),
    surfaceContainerHigh = Color(0xFF2A2B33), surfaceContainerHighest = Color(0xFF2F3039),
    outline = Color(0xFF5A5C66), outlineVariant = Color(0xFF44464F),
    error = Color(0xFFFF8A80),
)

private fun style(size: Int, line: Int, weight: FontWeight, spacing: Double = 0.0) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp)

/** Titel 20/28 · Abschnitt 12/16 · Notiz 15/22 · Editor 16/24 · Label 14/20 · Klein 12/16. */
private val NotesTypography by lazy {
    withFamily(Typography().copy(
        headlineSmall = style(20, 28, FontWeight.Medium),
        titleLarge = style(20, 28, FontWeight.Medium),
        titleMedium = style(16, 24, FontWeight.Medium),
        titleSmall = style(14, 20, FontWeight.Medium),
        bodyLarge = style(16, 24, FontWeight.Normal),
        bodyMedium = style(15, 22, FontWeight.Normal),
        bodySmall = style(12, 16, FontWeight.Normal),
        labelLarge = style(14, 20, FontWeight.Medium),
        labelMedium = style(12, 16, FontWeight.Medium, 0.5),
        labelSmall = style(12, 16, FontWeight.Normal),
    ), platformSansFamily)
}

private fun withFamily(t: Typography, family: FontFamily?): Typography = if (family == null) t else t.copy(
    displayLarge = t.displayLarge.copy(fontFamily = family), displayMedium = t.displayMedium.copy(fontFamily = family),
    displaySmall = t.displaySmall.copy(fontFamily = family), headlineLarge = t.headlineLarge.copy(fontFamily = family),
    headlineMedium = t.headlineMedium.copy(fontFamily = family), headlineSmall = t.headlineSmall.copy(fontFamily = family),
    titleLarge = t.titleLarge.copy(fontFamily = family), titleMedium = t.titleMedium.copy(fontFamily = family),
    titleSmall = t.titleSmall.copy(fontFamily = family), bodyLarge = t.bodyLarge.copy(fontFamily = family),
    bodyMedium = t.bodyMedium.copy(fontFamily = family), bodySmall = t.bodySmall.copy(fontFamily = family),
    labelLarge = t.labelLarge.copy(fontFamily = family), labelMedium = t.labelMedium.copy(fontFamily = family),
    labelSmall = t.labelSmall.copy(fontFamily = family),
)

/** Paper 2 · controls 8 · menus and dialogs 12 · chips round. */
private val NotesShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(12.dp),
)

@Composable
fun NotesTheme(content: @Composable () -> Unit) {
    val dark = systemDarkMode()
    MaterialTheme(
        colorScheme = dynamicColorSchemeOrNull(dark) ?: if (dark) Dark else Light,
        typography = NotesTypography,
        shapes = NotesShapes,
        content = content,
    )
}

/** Sticky colours: pastel backgrounds with always-dark text, so they stay recognisable in dark mode too. */
object NoteColors {
    private val colors = mapOf(
        "yellow" to (Color(0xFFFFF3A3) to Color(0xFFE6C300)),
        "green" to (Color(0xFFCCF0B3) to Color(0xFF43A047)),
        "blue" to (Color(0xFFC7DEFA) to Color(0xFF1E88E5)),
        "pink" to (Color(0xFFFBD0E3) to Color(0xFFD81B60)),
        "purple" to (Color(0xFFDDCDF7) to Color(0xFF7E57C2)),
        "orange" to (Color(0xFFFDD5A8) to Color(0xFFF57C00)),
        "gray" to (Color(0xFFE3E3E3) to Color(0xFF757575)),
    )
    private val labels = mapOf(
        "yellow" to "Gelb", "green" to "Grün", "blue" to "Blau", "pink" to "Pink", "purple" to "Lila", "orange" to "Orange", "gray" to "Grau",
    )
    val names: List<String> = colors.keys.toList()
    val text = Color(0xFF202124)

    /** Unknown colour names (newer versions) are displayed as yellow but never changed. */
    fun background(name: String?): Color = colors[name]?.first ?: colors.getValue("yellow").first
    fun accent(name: String?): Color = colors[name]?.second ?: colors.getValue("gray").second
    fun label(name: String): String = labels[name] ?: name
}
