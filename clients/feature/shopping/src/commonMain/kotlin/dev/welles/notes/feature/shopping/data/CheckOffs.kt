package dev.welles.notes.feature.shopping.data

import kotlin.time.Duration
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Checking off, shared by the list and the widget (one process): a checked item stays in place, struck through, for
 * [linger]; tapping it again in that time takes it back. Then it is put away (bought). Checked items that are not
 * [lingering] here (checked on another device, or the app died meanwhile) are not shown; they are put away after
 * [LEFTOVER_AFTER] (here at start, and by the server).
 */
class CheckOffs(
    private val repository: ShoppingRepository,
    private val linger: Duration = 1.seconds,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clock: Clock = Clock.System,
) {
    private val _lingering = MutableStateFlow<Set<String>>(emptySet())

    /** Items checked here whose second is not over yet. */
    val lingering: StateFlow<Set<String>> = _lingering.asStateFlow()

    private val timers = mutableMapOf<String, Job>()
    private val lock = Mutex()

    /** Called when an item was put away (e.g. to refresh widgets and send it right away). */
    var onPutAway: suspend () -> Unit = {}

    init {
        // Checks left behind by a process that died within the second: hidden everywhere, so put them away here too
        // (the server does the same, but not offline or on an older server).
        scope.launch {
            runCatching { lock.withLock { repository.complete(repository.leftovers(clock.now() - LEFTOVER_AFTER)) } }
                .onSuccess { if (it > 0) runCatching { onPutAway() } }
        }
    }

    suspend fun checkOff(id: String) = lock.withLock {
        if (id in _lingering.value) return@withLock
        // Gone or already checked (a tap on a row that was put away meanwhile): nothing to do.
        if (repository.item(id)?.checked != false) return@withLock
        // Lingering first, so the list never sees it checked but not lingering (it would blink out).
        _lingering.update { it + id }
        try {
            repository.setChecked(id, true)
        } catch (e: Throwable) {
            _lingering.update { it - id }
            throw e
        }
        timers[id] = scope.launch {
            delay(linger)
            val done = lock.withLock {
                timers.remove(id)
                if (id !in _lingering.value) return@withLock false
                // Under the lock: an undo cannot slip in between. A failure leaves it checked for the leftover sweep.
                runCatching { repository.complete(listOf(id)) }
                _lingering.update { it - id }
                true
            }
            if (done) runCatching { onPutAway() }
        }
    }

    /** Takes a check back while it is still shown. False if it was already put away. */
    suspend fun undo(id: String): Boolean = lock.withLock {
        if (id !in _lingering.value) return@withLock false
        timers.remove(id)?.cancel()
        // Unchecked first, so the list never sees it checked but not lingering.
        runCatching { repository.setChecked(id, false) }
        _lingering.update { it - id }
        true
    }

    /** A tap on an item: check it off, or take the check back while it lingers. */
    suspend fun toggle(id: String) {
        if (!undo(id)) checkOff(id)
    }

    /** [toggle] in this class's own scope: survives the screen that was tapped. */
    fun tap(id: String) {
        scope.launch { runCatching { toggle(id) } }
    }

    companion object {
        /** As on the server (ShoppingService.LeftoverAfter). */
        val LEFTOVER_AFTER = 1.minutes
    }
}
