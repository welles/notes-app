package dev.welles.notes.core.desktop

import java.io.File

/**
 * What sets one desktop app apart from the others, so two apps never share data or a login:
 * directories (`$XDG_DATA_HOME/<id>`, `$XDG_CONFIG_HOME/<id>`), keyring entry, single-instance socket, WM_CLASS
 * and the platform in the `Notes-Client` header (`Notes__MinClientVersion__<platform>` on the server).
 */
class DesktopAppSpec(
    /** Window title, tray, keyring label, "App" settings page. */
    val name: String,
    /** Directory name under the XDG base directories and WM_CLASS (= StartupWMClass of the .desktop file). */
    val id: String,
    val clientPlatform: String,
    /** Value of the `application` attribute of the keyring entry. */
    val secretApplication: String,
    /** File name in `$XDG_RUNTIME_DIR`. */
    val socketName: String = "$id.sock",
    /** Window and tray icon on the classpath. */
    val iconResource: String = "/$id.png",
) {
    val wmClass: String get() = id
    val secretAttributes: List<String> get() = listOf("application", secretApplication, "key", "server")
    fun secretLabel(url: String) = "$name ($url)"

    /** The directories, created on first use. */
    val dirs: DesktopDirs by lazy { DesktopDirs.of(id).create() }
}

/** XDG base directories of one app: data in $XDG_DATA_HOME/<id>, settings in $XDG_CONFIG_HOME/<id>. */
class DesktopDirs(val data: File, val config: File) {
    fun create() = apply { data.mkdirs(); config.mkdirs() }

    companion object {
        fun of(id: String, env: (String) -> String? = System::getenv, home: String = System.getProperty("user.home")) = DesktopDirs(
            data = File(env("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", id),
            config = File(env("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.config", id),
        )
    }
}

private object VersionAnchor

/** The app's version (the commit, set as `-Dnotes.version` by Gradle and the Nix wrapper). */
val DESKTOP_VERSION: String = System.getProperty("notes.version") ?: VersionAnchor::class.java.`package`?.implementationVersion ?: "0-dev"

/** WM_CLASS of the main window (matches StartupWMClass in the .desktop file); needs `--add-opens java.desktop/sun.awt.X11`. */
fun setWmClass(wmClass: String) = runCatching {
    val toolkit = java.awt.Toolkit.getDefaultToolkit()
    toolkit.javaClass.getDeclaredField("awtAppClassName").apply { isAccessible = true }.set(toolkit, wmClass)
}
