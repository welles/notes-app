package dev.welles.notes.feature.tasks

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Tasks to open in the list's editor from outside (a tap on a task in the widget). The list stays composed below the
 * editor (its scroll position and quick entry are kept), closing the editor shows it again. Conflated: a request made
 * before the list collects (cold start) waits, a newer one replaces it.
 */
class TaskOpenRequests {
    private val channel = Channel<String>(Channel.CONFLATED)
    val requests: Flow<String> = channel.receiveAsFlow()

    fun open(id: String) {
        channel.trySend(id)
    }
}
