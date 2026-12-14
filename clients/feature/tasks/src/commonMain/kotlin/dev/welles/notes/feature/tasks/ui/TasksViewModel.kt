package dev.welles.notes.feature.tasks.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.feature.tasks.TaskDates
import dev.welles.notes.feature.tasks.TaskGroup
import dev.welles.notes.feature.tasks.TaskList
import dev.welles.notes.feature.tasks.TaskView
import dev.welles.notes.feature.tasks.TaskViewSettings
import dev.welles.notes.feature.tasks.data.Task
import dev.welles.notes.feature.tasks.data.TaskCheckOffs
import dev.welles.notes.feature.tasks.data.TaskEdit
import dev.welles.notes.feature.tasks.data.TaskTick
import dev.welles.notes.feature.tasks.data.TaskRepository
import kotlinx.datetime.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TasksUiState(
    val loading: Boolean = true,
    val contextId: String? = null,
    val view: TaskView = TaskView(),
    /** Open tasks (and those ticked a moment ago) as shown. */
    val groups: List<TaskGroup> = emptyList(),
    /** Ticked here a moment ago: still shown, struck through. */
    val lingering: Set<String> = emptySet(),
    /** Changes at midnight: the rows' day labels follow. */
    val today: LocalDate? = null,
) {
    val empty: Boolean get() = groups.isEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
class TasksViewModel(
    private val repository: TaskRepository,
    private val contexts: ContextRepository,
    private val checkOffs: TaskCheckOffs,
    private val viewSettings: TaskViewSettings,
    private val dates: TaskDates = TaskDates(),
) : ViewModel() {

    val state: StateFlow<TasksUiState> = contexts.active.filterNotNull()
        .flatMapLatest { ctx ->
            val tasks: Flow<Pair<List<Task>, Set<String>>> = checkOffs.lingering.flatMapLatest { lingering ->
                repository.visible(ctx.id, lingering).map { it to lingering }
            }
            combine(tasks, viewSettings.observe(ctx.id), dates.todays) { (list, lingering), view, today ->
                TasksUiState(false, ctx.id, view, TaskList.arrange(list, view, today, lingering), lingering, today)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TasksUiState())

    /** From the quick entry: day and priority in [input] count ([dev.welles.notes.feature.tasks.TaskInput]). */
    fun add(input: String) = viewModelScope.launch {
        val ctx = state.value.contextId ?: contexts.activeIdOrDefault()
        val today = dates.today
        // Seen under "Heute", a new task without a day is for today (else it would vanish right away).
        repository.capture(ctx, input, today, dueDate = if (state.value.view.todayOnly) today else null)
    }

    /** The device's day, for what the quick entry recognises while typing. */
    fun today(): LocalDate = dates.today

    /** A recurring task ticked off here moved on (see [TaskCheckOffs.moved]). */
    val moved = checkOffs.moved

    fun undoTick(tick: TaskTick) = viewModelScope.launch { repository.undoTick(tick) }

    /** Tick, or take the tick back while it is still shown. */
    fun toggle(task: Task) = checkOffs.tap(task.id)

    fun setView(view: TaskView) = viewModelScope.launch { state.value.contextId?.let { viewSettings.save(it, view) } }

    /** Dropped after a drag: between its neighbours in the order shown. */
    fun drop(id: String, after: String?, before: String?) = viewModelScope.launch { repository.place(id, after, before) }
}

class TaskEditorViewModel(
    private val repository: TaskRepository,
    private val contexts: ContextRepository,
    private val viewSettings: TaskViewSettings,
    private val dates: TaskDates,
) : ViewModel() {
    val contextList: StateFlow<List<NotesContext>> = contexts.contexts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The day a new task starts with: today while the list shows only today (else it would vanish on saving). */
    suspend fun newTaskDay(): LocalDate? = if (viewSettings.get(contexts.activeIdOrDefault()).todayOnly) dates.today else null

    /** Whether the active context's list shows only today, as it changes (e.g. a widget's "+" turning it on). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val todayOnly: Flow<Boolean> = contexts.activeContextId
        .flatMapLatest { viewSettings.observe(contexts.activeIdOrDefault()) }
        .map { it.todayOnly }
        .distinctUntilChanged()

    suspend fun load(id: String): Task? = repository.get(id)
    fun observe(id: String) = repository.observe(id)

    /** Saves on leaving the editor. New tasks are only created with a title. */
    fun save(id: String?, edit: TaskEdit) = viewModelScope.launch {
        if (id == null) repository.create(contexts.activeIdOrDefault(), edit.title, edit.priority, edit.description, edit.dueDate,
            recurrence = edit.recurrence.takeIf { edit.recurrenceChanged && edit.dueDate != null }, reminders = edit.reminders)
        else repository.update(id, edit)
    }

    fun saveAndMove(id: String, edit: TaskEdit, contextId: String) = viewModelScope.launch {
        repository.update(id, edit)
        repository.moveToContext(id, contextId)
    }

    /** Saves [edit], then finishes the recurring task for good; [onDone] gets the tick for undo. */
    fun finish(id: String, edit: TaskEdit, onDone: (TaskTick) -> Unit) = viewModelScope.launch {
        repository.update(id, edit)
        repository.finish(id)?.let(onDone)
    }

    /** Saves [edit], then moves the task to its next day without counting as done. */
    fun skip(id: String, edit: TaskEdit, onDone: (TaskTick) -> Unit) = viewModelScope.launch {
        repository.update(id, edit)
        repository.skip(id, dates.today)?.let(onDone)
    }

    fun undo(tick: TaskTick) = viewModelScope.launch { repository.undoTick(tick) }

    fun moveTo(id: String, contextId: String) = viewModelScope.launch { repository.moveToContext(id, contextId) }
    fun redrawIcon(id: String) = viewModelScope.launch { repository.redrawIcon(id) }
    fun delete(id: String) = viewModelScope.launch { repository.delete(id) }
    fun restore(id: String) = viewModelScope.launch { repository.restore(id) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DoneViewModel(private val repository: TaskRepository, contexts: ContextRepository) : ViewModel() {
    /** Completed tasks of the active context, newest first; null while loading. */
    val tasks: StateFlow<List<Task>?> = contexts.active.filterNotNull()
        .flatMapLatest { repository.done(it.id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun reopen(task: Task) = viewModelScope.launch { repository.setCompleted(task.id, false) }
    fun delete(task: Task) = viewModelScope.launch { repository.delete(task.id) }
    fun restore(id: String) = viewModelScope.launch { repository.restore(id) }
}
