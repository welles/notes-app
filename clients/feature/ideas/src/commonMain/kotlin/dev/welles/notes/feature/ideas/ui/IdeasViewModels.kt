package dev.welles.notes.feature.ideas.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.feature.ideas.data.Idea
import dev.welles.notes.feature.ideas.data.IdeaAssist
import dev.welles.notes.feature.ideas.data.IdeaHistory
import dev.welles.notes.feature.ideas.data.IdeaRepository
import dev.welles.notes.feature.ideas.data.IdeaRevision
import dev.welles.notes.feature.ideas.data.ChatEnd
import dev.welles.notes.feature.ideas.data.IdeaWriting
import dev.welles.notes.feature.ideas.data.WriteOutcome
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

    /** The last request from outside (widget) to open an idea that was followed: each is followed once. */
    var opened: String? = null

    val archived: StateFlow<List<Idea>?> = contexts.active.filterNotNull()
        .flatMapLatest { repository.observeArchived(it.id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** A new idea from the field ([dictated]: the server's AI cleans it up); [onCreated] gets its id (to open it). */
    fun add(text: String, dictated: Boolean = false, onCreated: (String) -> Unit = {}) = viewModelScope.launch {
        repository.create(contexts.activeIdOrDefault(), text, assist = if (dictated) listOf(IdeaAssist.TIDY) else emptyList())?.let(onCreated)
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
    private val writing: IdeaWriting,
) : ViewModel() {
    val contextList: StateFlow<List<NotesContext>> = contexts.contexts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** All ideas (to link to, and to find those linked with the one open). */
    val all: StateFlow<List<Idea>> = repository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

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

    /** Hides a hint of the server's care for good. */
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

    /** Claude orders the idea (online); its version arrives with the sync started here. */
    suspend fun arrange(id: String): WriteOutcome = onServer(id) { writing.arrange(id, it) }

    /** Claude's questions about the idea (nothing is written). */
    suspend fun questions(id: String): Pair<WriteOutcome, List<String>> {
        val version = serverVersion(id) ?: return (if (offline) WriteOutcome.Offline else WriteOutcome.NotSynced) to emptyList()
        return writing.questions(id, version)
    }

    /** "Daraus Aufgabe machen" (online): the idea is sent first, its line linking to the task comes back with the sync. */
    suspend fun makeTask(id: String, title: String): WriteOutcome {
        val version = serverVersion(id)
        // Only with everything typed sent: an older copy sent later would drop the task's line.
        if (offline) return WriteOutcome.Offline
        if (version == null) return WriteOutcome.NotSynced
        return writing.makeTask(id, title).also { if (it == WriteOutcome.Done) sync.syncNow() }
    }

    private var chat: IdeaChat? = null

    /** The conversation about [id], as long as that idea stays open (a new one for another idea). */
    fun chat(id: String): IdeaChat = chat?.takeIf { it.ideaId == id } ?: IdeaChat(id, writing, viewModelScope) {
        if (serverVersion(id) != null) null else if (offline) ChatEnd.Offline else ChatEnd.NotSynced
    }.also { chat?.close(); chat = it }

    /** The idea was closed: its conversation goes. */
    fun endChat() {
        chat?.close()
        chat = null
    }

    /** "Ins Dokument übernehmen": Claude writes what came out of [messages] into the idea. */
    /** "Ausblenden": on the server, then the sync brings it. */
    suspend fun dismiss(id: String, type: String, other: String): WriteOutcome =
        writing.dismiss(id, type, other).also { if (it == WriteOutcome.Done) sync.syncNow() }

    /** "Verknüpfen": on the server, after what is typed here has reached it (else its line could lose a conflict). */
    suspend fun link(id: String, other: String): WriteOutcome = onServer(id) { writing.link(id, other) }

    /** "Zusammenführen": Claude writes [other] into the idea as the server has it now. */
    suspend fun merge(id: String, other: String): WriteOutcome = onServer(id) { writing.merge(id, it, other) }

    suspend fun adopt(id: String, messages: List<dev.welles.notes.feature.ideas.data.ChatMessage>): WriteOutcome = onServer(id) { writing.adopt(id, it, messages) }

    /** Claude writes [answers] (question to answer) into the idea. */
    suspend fun answer(id: String, answers: List<Pair<String, String>>): WriteOutcome = onServer(id) { writing.answer(id, it, answers) }

    /**
     * Brings back what was there before Claude's work, as an edit here (Claude's version stays in the history); only while
     * the idea is still [after], what Claude wrote. False if it changed since.
     */
    suspend fun undo(id: String, before: Pair<String, String>, after: Pair<String, String>?): Boolean {
        val now = repository.get(id) ?: return false
        if (after == null || ((now.title ?: "") to now.content) != after) return false
        repository.save(id, before.first, before.second)
        return true
    }

    private var offline = false

    /** Everything typed here sent first: Claude works on what is shown. */
    private suspend fun serverVersion(id: String): Long? {
        offline = !sync.syncNow()
        return repository.serverVersion(id)
    }

    private suspend fun onServer(id: String, call: suspend (Long) -> WriteOutcome): WriteOutcome {
        val version = serverVersion(id) ?: return if (offline) WriteOutcome.Offline else WriteOutcome.NotSynced
        return call(version).also { if (it == WriteOutcome.Done) sync.syncNow() }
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
