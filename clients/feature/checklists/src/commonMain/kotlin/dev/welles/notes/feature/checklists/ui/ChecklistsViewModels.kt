package dev.welles.notes.feature.checklists.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.feature.checklists.data.ChecklistRepository
import dev.welles.notes.feature.checklists.data.Overview
import dev.welles.notes.feature.checklists.data.Parent
import dev.welles.notes.feature.checklists.data.RunTree
import dev.welles.notes.feature.checklists.data.TemplateTree
import dev.welles.notes.feature.checklists.data.Tick
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

const val ROUTE_CHECKLISTS = "checklists"
const val ROUTE_TEMPLATE = "checklists/template"
const val ROUTE_RUN = "checklists/run"

fun templateRoute(id: String) = "$ROUTE_TEMPLATE?id=$id"
fun runRoute(id: String) = "$ROUTE_RUN?id=$id"

/** The start page: runs and templates of the active context. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChecklistsViewModel(private val repository: ChecklistRepository, private val contexts: ContextRepository) : ViewModel() {
    /** Null while loading. */
    val overview: StateFlow<Overview?> = contexts.active.filterNotNull()
        .flatMapLatest { repository.overview(it.id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun createTemplate(title: String, onCreated: (String) -> Unit) = viewModelScope.launch {
        onCreated(repository.createTemplate(contexts.activeIdOrDefault(), title))
    }

    fun createEmptyRun(title: String, onCreated: (String) -> Unit) = viewModelScope.launch {
        onCreated(repository.createEmptyRun(contexts.activeIdOrDefault(), title))
    }

    /** [onStarted] gets the new run, or null when the template is gone (deleted elsewhere meanwhile). */
    fun startRun(templateId: String, title: String, onStarted: (String?) -> Unit) = viewModelScope.launch {
        onStarted(repository.startRun(templateId, title))
    }
}

/**
 * One template or run: everything a page does with it. Writes run in the view model's scope, so leaving the page does
 * not cut them off.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChecklistViewModel(
    private val repository: ChecklistRepository,
    private val contexts: ContextRepository,
    private val settings: LocalSettingsDao,
) : ViewModel() {
    val contextList: StateFlow<List<NotesContext>> = contexts.contexts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun template(id: String): Flow<TemplateTree?> = repository.templateTree(id)
    fun run(id: String): Flow<RunTree?> = repository.runTree(id)

    /** "Abgehakte ausblenden", per device. */
    val hideChecked: StateFlow<Boolean> = settings.observe(HIDE_CHECKED).map { it == "1" }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setHideChecked(hide: Boolean) = viewModelScope.launch { settings.put(LocalSetting(HIDE_CHECKED, if (hide) "1" else "0")) }

    private fun go(block: suspend () -> Unit) = viewModelScope.launch { block() }

    // Templates
    fun renameTemplate(id: String, title: String) = go { repository.renameTemplate(id, title) }
    fun moveTemplate(id: String, contextId: String) = go { repository.moveTemplate(id, contextId) }
    fun moveTemplateBy(id: String, direction: Int) = go { repository.moveTemplateBy(id, direction) }
    fun deleteTemplate(id: String) = go { repository.deleteTemplate(id) }
    fun startRun(templateId: String, title: String, onStarted: (String?) -> Unit) = go { onStarted(repository.startRun(templateId, title)) }

    // Runs
    fun renameRun(id: String, title: String) = go { repository.renameRun(id, title) }
    fun closeRun(id: String) = go { repository.closeRun(id) }
    fun saveAsTemplate(runId: String, title: String, onSaved: () -> Unit) = go { if (repository.saveAsTemplate(runId, title) != null) onSaved() }
    fun setState(itemId: String, state: String?, onTicked: (Tick) -> Unit) = go { repository.setState(itemId, state)?.let(onTicked) }
    fun skipOpen(runId: String, sectionId: String?, onSkipped: (List<Tick>) -> Unit) = go { repository.skipOpen(runId, sectionId).takeIf { it.isNotEmpty() }?.let(onSkipped) }
    fun undo(ticks: List<Tick>) = go { repository.undo(ticks) }

    // Sections and points
    fun addSection(parent: Parent, title: String, alsoInTemplate: Boolean) = go { repository.addSection(parent, title, alsoInTemplate) }
    fun renameSection(id: String, title: String) = go { repository.renameSection(id, title) }
    fun deleteSection(id: String) = go { repository.deleteSection(id) }
    fun moveSectionBy(id: String, direction: Int) = go { repository.moveSectionBy(id, direction) }
    fun addItem(parent: Parent, sectionId: String?, title: String, alsoInTemplate: Boolean) = go { repository.addItem(parent, sectionId, title, alsoInTemplate) }
    fun updateItem(id: String, title: String, note: String?) = go { repository.updateItem(id, title, note) }
    fun deleteItem(id: String) = go { repository.deleteItem(id) }
    fun restoreItem(id: String) = go { repository.restoreItem(id) }
    fun adopt(id: String) = go { repository.adopt(id) }
    fun updateInTemplate(id: String) = go { repository.updateInTemplate(id) }
    fun removeFromTemplate(id: String) = go { repository.removeFromTemplate(id) }

    companion object {
        const val HIDE_CHECKED = "checklists.hideChecked"
    }
}
