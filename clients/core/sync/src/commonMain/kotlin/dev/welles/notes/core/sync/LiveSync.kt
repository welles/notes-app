package dev.welles.notes.core.sync

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Live sync: keeps a Server-Sent-Events connection open and triggers the normal sync when the server reports a
 * version newer than ours (desktop while running, Android also in the background through its LiveSyncService). Servers without the capability `sync.events`
 * are left alone (polling as before).
 */
class LiveSync(
    private val controller: SyncController,
    private val credentials: CredentialStore,
    private val apiFactory: (ServerConfig) -> NotesApi,
    private val scope: CoroutineScope,
    private val minBackoff: Duration = 1.seconds,
    private val maxBackoff: Duration = 10.seconds,
    /** Only wake up for these entity types (same as the engine's pull filter); null = all. */
    private val types: Set<String>? = null,
    /** How long to wait for the sync asked for when the capabilities are unknown, before asking again. */
    private val capabilityWait: Duration = 60.seconds,
) {
    private var job: Job? = null
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    /** What a version newer than ours does; Android hands it to WorkManager while in the background (no wake lock here). */
    var onBehind: () -> Unit = { controller.requestSync() }

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { run() }
    }

    fun stop() {
        job?.cancel()
        job = null
        _connected.value = false
    }

    private suspend fun run() {
        var backoff = minBackoff
        while (scope.isActive) {
            val config = credentials.load()
            if (config == null) {
                delay(60.seconds)
                continue
            }
            // Sync paused on purpose (credentials, app too old): that needs the user, not a connection every few seconds.
            if (paused(controller.state.value.status)) {
                // A sync attempt (Syncing) is not yet an end of the pause; only its settled result is.
                controller.state.first { it.status !is SyncStatus.Syncing && !paused(it.status) }
                continue
            }
            // Capabilities are known after a successful sync. None yet (e.g. offline since the start): ask for one every
            // [capabilityWait] instead of waiting for the controller's retry (up to 10 min apart).
            var capabilities = controller.state.value.capabilities
            if (capabilities.isEmpty()) {
                controller.requestSync()
                capabilities = withTimeoutOrNull(capabilityWait) { controller.state.first { it.capabilities.isNotEmpty() } }?.capabilities
                    ?: continue
            }
            if ("sync.events" !in capabilities) {
                delay(60.seconds)
                continue
            }
            try {
                val filter = types?.takeIf { SyncEngine.CAPABILITY_TYPES in capabilities }
                apiFactory(config).events(filter).collect { version ->
                    _connected.value = true
                    backoff = minBackoff
                    if (version > controller.cursor()) onBehind()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // network gone, server restarted, proxy timeout … → reconnect with backoff
            }
            _connected.value = false
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(maxBackoff)
        }
    }

    private fun paused(status: SyncStatus) = status is SyncStatus.UpdateRequired || (status is SyncStatus.Failed && status.credentials)
}
