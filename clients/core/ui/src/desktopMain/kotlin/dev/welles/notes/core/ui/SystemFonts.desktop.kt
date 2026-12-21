package dev.welles.notes.core.ui

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.SystemFont
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.jetbrains.skia.FontMgr

internal actual val platformSansFamily: FontFamily? by lazy { SystemFonts.names.sans?.let(SystemFonts::family) }

actual val monospaceFamily: FontFamily by lazy { SystemFonts.names.mono?.let(SystemFonts::family) ?: FontFamily.Monospace }

/**
 * The font families installed on this machine that [installedFontFamily] accepts, sorted and without duplicates.
 * Looked up once per process (one match per family: call it off the UI thread).
 * Fontconfig also lists secondary names of a font (e.g. "DejaVu Sans Condensed" for a face of "DejaVu Sans"), which
 * Skia then matches under its primary name: those are left out.
 */
fun installedFontFamilies(): List<String> = installedFamilies

private val installedFamilies: List<String> by lazy { runCatching {
    val mgr = FontMgr.default
    (0 until mgr.familiesCount).map(mgr::getFamilyName).filter { it.isNotBlank() && !it.startsWith(".") }
        .mapNotNull(SystemFonts::installedName)
        .distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
}.getOrDefault(emptyList()) }

/** The installed family [name] (any case), null if it is not installed. */
fun installedFontFamily(name: String): FontFamily? =
    name.trim().takeIf { it.isNotEmpty() }?.let(SystemFonts::installedName)?.let(SystemFonts::family)

/**
 * Starts looking the fonts up on a background thread, called at start once the process is the running instance: the
 * lookup runs commands (up to 2 s each when the session bus hangs). Usually done before the first window; if not, the
 * theme waits for the rest of it.
 */
fun preloadSystemFonts() {
    thread(isDaemon = true, name = "system-fonts") { runCatching { platformSansFamily; monospaceFamily } }
}

/**
 * The desktop's own fonts. Compose fixes the Linux default to "Noto Sans" (then DejaVu Sans, Arial) and ignores what the
 * desktop is set to. In this order:
 * 1. `NOTES_FONT` / `NOTES_MONO_FONT` (family names), for tests and as a manual override;
 * 2. the font setting of the desktop in `XDG_CURRENT_DESKTOP`: KDE (`kdeglobals`), Cinnamon, MATE, XFCE, GNOME and its
 *    relatives (gsettings / xfconf, Pango font descriptions like `'Ubuntu Bold 11'`);
 * 3. fontconfig's `sans-serif` / `monospace` (`fc-match`).
 * A family that Skia does not find is skipped (the next source is asked). Only the family is taken over (not the size: the app keeps its type
 * scale); read once at start.
 */
internal object SystemFonts {
    data class Names(val sans: String?, val mono: String?)

    val names: Names by lazy { detect(installed = ::installed) }

    @OptIn(ExperimentalTextApi::class)
    fun family(name: String): FontFamily = FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).flatMap { w ->
            listOf(SystemFont(name, w, FontStyle.Normal), SystemFont(name, w, FontStyle.Italic))
        },
    )

    private fun installed(name: String): Boolean = installedName(name) != null

    /** The family name as installed (its own spelling), null if Skia does not have [name]. */
    fun installedName(name: String): String? = runCatching {
        FontMgr.default.matchFamilyStyle(name, org.jetbrains.skia.FontStyle.NORMAL)?.familyName?.takeIf { it.equals(name, ignoreCase = true) }
    }.getOrNull()

    fun detect(
        env: (String) -> String? = System::getenv,
        run: (List<String>) -> String? = ::output,
        configHome: File = defaultConfigHome(),
        installed: (String) -> Boolean = { true },
    ): Names {
        val override = Names(env("NOTES_FONT")?.trim()?.ifEmpty { null }, env("NOTES_MONO_FONT")?.trim()?.ifEmpty { null })
        val desktops = env("XDG_CURRENT_DESKTOP").orEmpty().split(':').map { it.trim().uppercase() }
        // Candidates per setting: a Pango description gives several (see pangoCandidates), the first installed one wins.
        fun gsettings(schema: String, key: String) = run(listOf("gsettings", "get", schema, key))?.let(::pangoCandidates).orEmpty()
        fun xfconf(property: String) = run(listOf("xfconf-query", "-c", "xsettings", "-p", property))?.let(::pangoCandidates).orEmpty()
        val fromDesktop: Pair<List<String>, List<String>> by lazy { when {
            "KDE" in desktops -> kdeFonts(File(configHome, "kdeglobals")).let { listOfNotNull(it.sans) to listOfNotNull(it.mono) }
            desktops.any { it == "X-CINNAMON" || it == "CINNAMON" } ->
                gsettings("org.cinnamon.desktop.interface", "font-name") to gsettings("org.gnome.desktop.interface", "monospace-font-name")
            "MATE" in desktops -> gsettings("org.mate.interface", "font-name") to gsettings("org.mate.interface", "monospace-font-name")
            "XFCE" in desktops -> xfconf("/Gtk/FontName") to xfconf("/Gtk/MonospaceFontName")
            desktops.any { it in setOf("GNOME", "UNITY", "BUDGIE", "PANTHEON", "GNOME-CLASSIC", "GNOME-FLASHBACK") } ->
                gsettings("org.gnome.desktop.interface", "font-name") to gsettings("org.gnome.desktop.interface", "monospace-font-name")
            else -> emptyList<String>() to emptyList()
        } }
        fun fcMatch(pattern: String) = listOfNotNull(run(listOf("fc-match", "-f", "%{family[0]}", pattern))?.trim()?.ifEmpty { null })
        fun first(vararg sources: () -> List<String>) = sources.asSequence().flatMap { it() }.firstOrNull(installed)
        return Names(
            sans = first({ listOfNotNull(override.sans) }, { fromDesktop.first }, { fcMatch("sans-serif") }),
            mono = first({ listOfNotNull(override.mono) }, { fromDesktop.second }, { fcMatch("monospace") }),
        )
    }

    /** Pango's style words, compared without hyphens (Pango accepts `SemiBold` as well as `Semi-Bold`). */
    private val pangoWords = setOf(
        "normal", "regular", "roman", "oblique", "italic", "smallcaps", "thin", "ultralight", "extralight", "light",
        "semilight", "demilight", "book", "medium", "semibold", "demibold", "bold", "ultrabold", "extrabold", "heavy",
        "black", "ultraheavy", "extraheavy", "ultrablack", "extrablack", "ultracondensed", "extracondensed", "condensed",
        "semicondensed", "semiexpanded", "expanded", "extraexpanded", "ultraexpanded",
    )

    /**
     * Families to try for a Pango font description (`[FAMILY-LIST] [STYLE-OPTIONS] [SIZE]`), in order: each family of the
     * list as written, then without trailing style words, as the style may belong to the name (`Ubuntu Condensed`,
     * `Arial Black`) or not (`Noto Sans SemiBold`). `'Cantarell, Noto Sans Bold 11'` → Cantarell, Noto Sans Bold, Noto Sans.
     */
    internal fun pangoCandidates(description: String): List<String> {
        var words = description.trim().trim('\'', '"').trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.lastOrNull()?.matches(Regex("""\d+(\.\d+)?(px)?""")) == true) words = words.dropLast(1)
        return words.joinToString(" ").split(',').map { it.trim() }.filter { it.isNotEmpty() }.flatMap { family ->
            var w = family.split(' ')
            while (w.size > 1 && w.last().lowercase().replace("-", "") in pangoWords) w = w.dropLast(1)
            listOf(family, w.joinToString(" ")).distinct()
        }
    }

    /** `[General] font=Noto Sans,10,-1,5,50,0,0,0,0,0` and `fixed=Hack,10,…`. */
    internal fun kdeFonts(file: File): Names {
        if (!file.exists()) return Names(null, null)
        val lines = runCatching { file.readLines() }.getOrNull() ?: return Names(null, null)
        val section = lines.indexOfFirst { it.trim() == "[General]" }
        if (section < 0) return Names(null, null)
        val general = lines.drop(section + 1).takeWhile { !it.trim().startsWith("[") }
        fun value(key: String) = general.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.substringBefore(',')?.trim()?.ifEmpty { null }
        return Names(value("font"), value("fixed"))
    }

    /** Empty counts as unset (XDG). */
    private fun defaultConfigHome() = File(System.getenv("XDG_CONFIG_HOME")?.ifEmpty { null } ?: (System.getProperty("user.home") + "/.config"))

    /** Output of a short command, null if it is missing, fails or hangs. */
    private fun output(command: List<String>): String? = runCatching {
        // stderr apart: a GLib warning must not end up in the font name.
        val p = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        if (!p.waitFor(2, TimeUnit.SECONDS)) { p.destroyForcibly(); return null }
        p.inputStream.bufferedReader().readText().takeIf { p.exitValue() == 0 }
    }.getOrNull()
}
