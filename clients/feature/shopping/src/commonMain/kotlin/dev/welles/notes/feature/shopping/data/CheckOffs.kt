package dev.welles.notes.feature.shopping.data

import kotlin.time.Duration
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
 * [lingering] here (checked on another device, or the app died meanwhile) are not shown; the server puts them away.
 */
class CheckOffs(
    private val repository: ShoppingRepository,
    private val linger: Duration = 1.seconds,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _lingering = MutableStateFlow<Set<String>>(emptySet())

    /** Items checked here whose second is not over yet. */
    val lingering: StateFlow<Set<String>> = _lingering.asStateFlow()

    private val timers = mutableMapOf<String, Job>()
    private val lock = Mutex()

    /** Called when an item was put away (e.g. to refresh widgets right away). */
    var onPutAway: suspend () -> Unit = {}

    suspend fun checkOff(id: String) = lock.withLock {
        if (id in _lingering.value) return@withLock
        repository.setChecked(id, true)
        _lingering.update { it + id }
        timers[id] = scope.launch {
            delay(linger)
            val done = lock.withLock {
                timers.remove(id)
                if (id !in _lingering.value) return@withLock false
                // Under the lock: an undo cannot slip in between.
                try {
                    repository.complete(listOf(id))
                } finally {
                    _lingering.update { it - id }
                }
                true
            }
            if (done) runCatching { onPutAway() }
        }
    }

    /** Takes a check back while it is still shown. False if it was already put away. */
    suspend fun undo(id: String): Boolean = lock.withLock {
        if (id !in _lingering.value) return@withLock false
        timers.remove(id)?.cancel()
        _lingering.update { it - id }
        repository.setChecked(id, false)
        true
    }

    /** A tap on an item: check it off, or take the check back while it lingers. */
    suspend fun toggle(id: String) {
        if (!undo(id)) checkOff(id)
    }
}
