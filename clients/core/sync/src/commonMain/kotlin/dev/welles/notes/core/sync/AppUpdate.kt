package dev.welles.notes.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * An Android app the server brings along (`/api/app/<app>`): built by CI from the same commit as the server, so the
 * app only sees an update once the server runs it. [versionCode] counts the commits that changed the clients.
 */
data class AppRelease(val versionCode: Int, val versionName: String, val apkUrl: String, val size: Long, val sha256: String?)

/**
 * Where the server offers one of the client apps: `/api/app/<path>` describes it, `/api/app/<path>/<apkName>` is the APK.
 * Each app has its own (and its own versions), so one never sees the other's update.
 */
data class AppChannel(val path: String, val apkName: String)

object AppReleases {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    internal data class AndroidAppInfo(val versionCode: Int, val versionName: String, val size: Long = 0, val sha256: String? = null)

    /** The server's answer, or null if it is not one (e.g. Cloudflare's login page). */
    fun parse(text: String, baseUrl: String, channel: AppChannel): AppRelease? {
        val info = runCatching { json.decodeFromString(AndroidAppInfo.serializer(), text) }.getOrNull() ?: return null
        if (info.versionCode <= 0) return null
        // One normalised checksum for the address and the check (an unusable one counts as none).
        val sha256 = info.sha256?.lowercase()?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
        return AppRelease(info.versionCode, info.versionName, apkUrl(baseUrl, channel, sha256), info.size, sha256)
    }

    /**
     * The APK, keyed by its content (`?v=<sha256>`): a cache on the way (Cloudflare caches *.apk by default) cannot hand
     * out an older APK for a newer version. Without a checksum (older server) the plain URL.
     */
    internal fun apkUrl(baseUrl: String, channel: AppChannel, sha256: String?): String {
        val url = "${baseUrl.trimEnd('/')}/api/app/${channel.path}/${channel.apkName}"
        return if (sha256 == null) url else "$url?v=$sha256"
    }

    /** The app the server offers; null if it has none (404). Throws on network/HTTP errors. */
    suspend fun latest(http: HttpClient, config: ServerConfig, channel: AppChannel): AppRelease? {
        val response = http.get("${config.url.trimEnd('/')}/api/app/${channel.path}") {
            config.accessHeaders().forEach { (name, value) -> header(name, value) }
        }
        if (response.status.value == 404) return null
        if (!response.status.isSuccess()) error("Server: HTTP ${response.status.value}")
        if (!response.headers["Content-Type"].orEmpty().contains("json")) error("Keine Antwort vom Server (Cloudflare-Login?)")
        return parse(response.bodyAsText(), config.url, channel)
    }
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    /** The system setting "Install unknown apps" must be allowed for the app first. */
    data class NeedsPermission(val release: AppRelease) : UpdateState
    /** [progress] 0..1, null while the size is unknown. */
    data class Downloading(val release: AppRelease, val progress: Float?) : UpdateState
    /** Downloaded and verified; installing ends the app, so it starts only on request (or with the settings section on screen). */
    data class Ready(val release: AppRelease) : UpdateState
    /** Handed to the system installer, which asks for confirmation. */
    data class Installing(val release: AppRelease) : UpdateState
    data class Failed(val message: String, val release: AppRelease? = null) : UpdateState
}

/** Optional self-update (Android release builds, from the APK the server brings along). */
interface AppUpdater {
    val currentVersion: String
    val state: StateFlow<UpdateState>

    /** Checks now (button in the settings). */
    fun check()

    /** Checks if the last check is long enough ago (app comes to the foreground). */
    fun checkIfDue()

    /** Downloads the available release ([UpdateState.Ready]); in that state: starts the installation. */
    fun install()
}
