package dev.welles.notes.feature.tasks.data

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
 * Ticking tasks off, shared by the list and the widget (one process): a ticked task is completed right away (so it
 * survives the process) but stays in place, struck through, for [linger]; tapping it again in that time reopens it.
 * After that it leaves the list ([onSettled]).
 */
class TaskCheckOffs(
    private val repository: TaskRepository,
    private val linger: Duration = 1.seconds,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _lingering = MutableStateFlow<Set<String>>(emptySet())

    /** Tasks ticked here whose second is not over yet. */
    val lingering: StateFlow<Set<String>> = _lingering.asStateFlow()

    private val timers = mutableMapOf<String, Job>()
    private val lock = Mutex()

    /** Called when a ticked task left the list (e.g. to refresh widgets and send it right away). */
    var onSettled: suspend () -> Unit = {}

    suspend fun complete(id: String) = lock.withLock {
        if (id in _lingering.value) return@withLock
        // Gone or already completed (a tap on a row that left meanwhile): nothing to do.
        if (repository.get(id)?.completed != false) return@withLock
        // Lingering first, so the list never sees it completed but not lingering (it would blink out).
        _lingering.update { it + id }
        try {
            repository.setCompleted(id, true)
        } catch (e: Throwable) {
            _lingering.update { it - id }
            throw e
        }
        timers[id] = scope.launch {
            delay(linger)
            val done = lock.withLock {
                timers.remove(id)
                if (id !in _lingering.value) return@withLock false
                _lingering.update { it - id }
                true
            }
            if (done) runCatching { onSettled() }
        }
    }

    /** Takes a tick back while it is still shown. False if the task already left. */
    suspend fun undo(id: String): Boolean = lock.withLock {
        if (id !in _lingering.value) return@withLock false
        timers.remove(id)?.cancel()
        // Reopened first, so the list never sees it completed but not lingering.
        runCatching { repository.setCompleted(id, false) }
        _lingering.update { it - id }
        true
    }

    /** A tap on a task's box: tick it, or take the tick back while it lingers. */
    suspend fun toggle(id: String) {
        if (!undo(id)) complete(id)
    }

    /** [toggle] in this class's own scope: survives the screen that was tapped. */
    fun tap(id: String) {
        scope.launch { runCatching { toggle(id) } }
    }
}
