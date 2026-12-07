package dev.welles.notes.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Composable
actual fun dynamicColorSchemeOrNull(dark: Boolean): ColorScheme? = null

actual val touchFirst: Boolean = false

/** Follows the desktop's light/dark setting while the app runs (see [LinuxDarkMode]). */
@Composable
actual fun systemDarkMode(): Boolean {
    val composeGuess = isSystemInDarkTheme()
    val detected by LinuxDarkMode.state.collectAsState()
    return detected ?: composeGuess
}

/**
 * Compose cannot read the theme of Linux desktops itself. In this order:
 * 1. `NOTES_DARK` (1/true or 0/false), for tests;
 * 2. the freedesktop appearance setting from the desktop portal (`color-scheme`: 1 dark, 2 light), which Cinnamon
 *    (xdg-desktop-portal-xapp) and KDE Plasma (xdg-desktop-portal-kde) both answer;
 * 3. hints for desktops without a portal: `GTK_THEME` (…:dark), GNOME's `color-scheme` (only an explicit prefer-*;
 *    Cinnamon leaves it at "default"), Cinnamon's GTK theme name, KDE's colour scheme in kdeglobals.
 * Checked again every few seconds, so switching the desktop's theme switches the open windows too.
 */
internal object LinuxDarkMode {
    private val flow = MutableStateFlow<Boolean?>(null)
    private var started = false

    val state: StateFlow<Boolean?>
        get() {
            synchronized(this) {
                if (!started) {
                    started = true
                    poll()
                    thread(isDaemon = true, name = "dark-mode") {
                        while (true) {
                            Thread.sleep(POLL_MS)
                            poll()
                        }
                    }
                }
            }
            return flow
        }

    private const val POLL_MS = 5_000L
    private val PORTAL = listOf("gdbus", "call", "--session", "--dest", "org.freedesktop.portal.Desktop", "--object-path", "/org/freedesktop/portal/desktop",
        // Read, not ReadOne: ReadOne only exists from Settings interface version 2.
        "--method", "org.freedesktop.portal.Settings.Read", "org.freedesktop.appearance", "color-scheme")
    private var lastFromPortal = false

    /** One check. A portal that answered before and fails once (busy, timeout) keeps its answer instead of the hints. */
    private fun poll() {
        var portalCalled = false
        var portalReply: String? = null
        val result = detect(run = { cmd -> output(cmd).also { if (cmd == PORTAL) { portalCalled = true; portalReply = it } } })
        if (portalCalled && portalReply == null && lastFromPortal) return
        lastFromPortal = portalReply?.let { portalScheme(it) } != null
        flow.value = result
    }

    fun detect(env: (String) -> String? = System::getenv, run: (List<String>) -> String? = ::output, configHome: File = defaultConfigHome()): Boolean? {
        env("NOTES_DARK")?.let { return it == "1" || it.equals("true", true) }
        run(PORTAL)?.let { portalScheme(it) }?.let { return it }
        env("GTK_THEME")?.let { if (it.contains("dark", true)) return true }
        run(listOf("gsettings", "get", "org.gnome.desktop.interface", "color-scheme"))?.let {
            if (it.contains("prefer-dark")) return true
            if (it.contains("prefer-light")) return false
        }
        run(listOf("gsettings", "get", "org.cinnamon.desktop.interface", "gtk-theme"))?.takeIf { it.isNotBlank() }?.let { return it.contains("dark", true) }
        return kdeDark(File(configHome, "kdeglobals"))
    }

    /** `(<<uint32 1>>,)` → dark, `2` → light, `0` (no preference) → null. */
    internal fun portalScheme(reply: String): Boolean? = when (Regex("""uint32 (\d)""").find(reply)?.groupValues?.get(1)) {
        "1" -> true
        "2" -> false
        else -> null
    }

    /** Scheme name with "dark", else the window background of the scheme (`[Colors:Window] BackgroundNormal=r,g,b`). */
    internal fun kdeDark(file: File): Boolean? {
        if (!file.exists()) return null
        val lines = runCatching { file.readLines() }.getOrNull() ?: return null
        lines.firstOrNull { it.startsWith("ColorScheme=") }?.let { if (it.contains("dark", true)) return true }
        val section = lines.indexOfFirst { it.trim() == "[Colors:Window]" }
        if (section >= 0) {
            val bg = lines.drop(section + 1).takeWhile { !it.startsWith("[") }.firstOrNull { it.startsWith("BackgroundNormal=") }
            val rgb = bg?.substringAfter('=')?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
            if (rgb != null && rgb.size >= 3) return 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2] < 128
        }
        return lines.firstOrNull { it.startsWith("ColorScheme=") }?.let { false }
    }

    private fun defaultConfigHome() = File(System.getenv("XDG_CONFIG_HOME") ?: (System.getProperty("user.home") + "/.config"))

    /** Output of a short command, null if it is missing, fails or hangs. */
    private fun output(command: List<String>): String? = runCatching {
        val p = ProcessBuilder(command).redirectErrorStream(true).start()
        if (!p.waitFor(2, TimeUnit.SECONDS)) { p.destroyForcibly(); return null }
        p.inputStream.bufferedReader().readText().takeIf { p.exitValue() == 0 }
    }.getOrNull()
}
