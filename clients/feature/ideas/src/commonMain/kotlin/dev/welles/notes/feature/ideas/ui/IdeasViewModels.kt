package dev.welles.notes.feature.ideas.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.feature.ideas.data.Idea
import dev.welles.notes.feature.ideas.data.IdeaHistory
import dev.welles.notes.feature.ideas.data.IdeaRepository
import dev.welles.notes.feature.ideas.data.IdeaRevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The living ideas of the active context (last touched first) and the archive. */
@OptIn(ExperimentalCoroutinesApi::class)
class IdeasViewModel(private val repository: IdeaRepository, private val contexts: ContextRepository) : ViewModel() {
    /** Null while loading. */
    val living: StateFlow<List<Idea>?> = contexts.active.filterNotNull()
        .flatMapLatest { repository.observeLiving(it.id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val archived: StateFlow<List<Idea>?> = contexts.active.filterNotNull()
        .flatMapLatest { repository.observeArchived(it.id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** A new idea from the field; [onCreated] gets its id (to open it). */
    fun add(text: String, onCreated: (String) -> Unit = {}) = viewModelScope.launch {
        repository.create(contexts.activeIdOrDefault(), text)?.let(onCreated)
    }
}

/** What the history shows: loading, the versions, or why there are none. */
sealed interface HistoryState {
    data object Loading : HistoryState
    data class Loaded(val revisions: List<IdeaRevision>) : HistoryState

    /** Offline, not connected or the server failed: the history is online only. */
    data class Failed(val message: String) : HistoryState

    /** The server does not know the idea yet (made here, not synced). */
    data object NotYetSynced : HistoryState
}

/** One idea in the editor: saving, archiving, moving, deleting, the history. */
class IdeaEditorViewModel(
    private val repository: IdeaRepository,
    private val contexts: ContextRepository,
    private val history: IdeaHistory,
    private val sync: SyncController,
) : ViewModel() {
    val contextList: StateFlow<List<NotesContext>> = contexts.contexts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun observe(id: String): Flow<Idea?> = repository.observe(id)
    suspend fun load(id: String): Idea? = repository.get(id)

    /** The context a new idea goes to: the active one when the editor opened. */
    suspend fun activeContextId(): String = contexts.activeIdOrDefault()

    /** Creates the idea under [id] (only with text) or saves the edit against [base]; false when nothing was created. */
    suspend fun save(id: String, contextId: String, base: Pair<String, String>?, title: String, content: String, create: Boolean): Boolean =
        repository.edit(id, contextId, base, title, content, create)

    /** Saving after the editor is gone (leaving it). */
    fun saveLater(id: String, contextId: String, base: Pair<String, String>?, title: String, content: String, create: Boolean) =
        viewModelScope.launch { save(id, contextId, base, title, content, create) }

    fun setState(id: String, state: String?) = viewModelScope.launch { repository.setState(id, state) }
    fun moveTo(id: String, contextId: String) = viewModelScope.launch { repository.moveToContext(id, contextId) }
    fun delete(id: String) = viewModelScope.launch { repository.delete(id) }
    fun restore(id: String) = viewModelScope.launch { repository.restore(id) }

    suspend fun revisions(id: String): HistoryState = try {
        // Local edits first, so the history shows them.
        sync.syncNow()
        history.revisions(id)?.let { HistoryState.Loaded(it) } ?: HistoryState.NotYetSynced
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        HistoryState.Failed(if (e is dev.welles.notes.core.sync.ServerCalls.NotConnected) "Nicht verbunden" else "Verlauf nur online")
    }

    /** Brings back [revision]; true when the server took it (the idea follows with the sync started here). */
    suspend fun restoreRevision(id: String, revision: String): Boolean = try {
        history.restore(id, revision).also { if (it) sync.syncNow() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}
