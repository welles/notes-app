package dev.welles.notes.feature.tasks

import kotlinx.datetime.LocalDate
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.feature.tasks.data.Task
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Order of the open tasks. [stored] is kept in device settings: keep the values. */
enum class TaskSort(val stored: String, val label: String) {
    Manual("manual", "Manuell"),
    Newest("newest", "Neueste zuerst"),
    Oldest("oldest", "Älteste zuerst"),
    Alphabetical("az", "A–Z");

    companion object {
        fun of(stored: String?) = entries.firstOrNull { it.stored == stored } ?: Manual
    }
}

/** How a list shows its tasks (per context in the app, per widget on the home screen). */
/** [todayOnly]: only tasks planned for today (or a past day, see [TaskDates]). */
data class TaskView(val groupByPriority: Boolean = false, val sort: TaskSort = TaskSort.Manual, val todayOnly: Boolean = false)

/** A run of tasks of one [priority] (null: none, or the whole list when not grouped). */
data class TaskGroup(val priority: Int?, val tasks: List<Task>)

object TaskList {
    /** Group order: highest priority first, tasks without one last. */
    private val GROUP_ORDER = listOf(1, 2, 3, null)

    fun sorted(tasks: List<Task>, sort: TaskSort): List<Task> = when (sort) {
        TaskSort.Manual -> tasks.sortedWith(compareBy<Task> { it.position }.thenBy { it.createdAt }.thenBy { it.id })
        TaskSort.Newest -> tasks.sortedWith(compareByDescending<Task> { it.createdAt }.thenByDescending { it.id })
        TaskSort.Oldest -> tasks.sortedWith(compareBy<Task> { it.createdAt }.thenBy { it.id })
        TaskSort.Alphabetical -> tasks.sortedWith(compareBy<Task> { TaskText.sortKey(it.title) }.thenBy { it.title }.thenBy { it.id })
    }

    /** The tasks as shown: only today's if wanted, sorted, and by priority if wanted (empty groups left out). */
    fun arrange(tasks: List<Task>, view: TaskView, today: LocalDate = TaskDates().today, lingering: Set<String> = emptySet()): List<TaskGroup> {
        // Ticked a moment ago stays for its second, also a recurring one that moved to a later day.
        val shown = if (view.todayOnly) tasks.filter { t -> t.id in lingering || t.dueDate != null && t.dueDate <= today } else tasks
        val sorted = sorted(shown, view.sort)
        if (!view.groupByPriority) return if (sorted.isEmpty()) emptyList() else listOf(TaskGroup(null, sorted))
        val byPriority = sorted.groupBy { it.priority }
        return GROUP_ORDER.mapNotNull { p -> byPriority[p]?.let { TaskGroup(p, it) } }
    }

    /**
     * After a drag: the neighbours of [id] within its group in [groups] (the order shown), as (after, before) for
     * [dev.welles.notes.feature.tasks.data.TaskRepository.place].
     */
    fun neighbours(groups: List<TaskGroup>, id: String): Pair<String?, String?>? {
        val list = groups.firstOrNull { g -> g.tasks.any { it.id == id } }?.tasks ?: return null
        val i = list.indexOfFirst { it.id == id }
        return list.getOrNull(i - 1)?.id to list.getOrNull(i + 1)?.id
    }

    /** Moves [from] to the place of [to] if both are in the same group (drags do not change the priority). */
    fun move(groups: List<TaskGroup>, from: String, to: String): List<TaskGroup> = groups.map { g ->
        val f = g.tasks.indexOfFirst { it.id == from }
        val t = g.tasks.indexOfFirst { it.id == to }
        if (f < 0 || t < 0) g else g.copy(tasks = g.tasks.toMutableList().apply { add(t, removeAt(f)) })
    }
}

/** Text helpers for sorting and matching titles. */
object TaskText {
    private val FOLD = mapOf('ä' to "a", 'ö' to "o", 'ü' to "u", 'ß' to "ss", 'é' to "e", 'è' to "e", 'à' to "a", 'á' to "a")

    /** Lower case without umlauts and accents ("Äpfel" sorts with "apfel"). */
    fun fold(text: String): String = buildString { text.lowercase().forEach { c -> append(FOLD[c] ?: c) } }

    fun sortKey(title: String) = fold(title).trim()

    /** For matching: folded, punctuation as spaces, single spaces. */
    fun normalize(text: String): String = fold(text).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}

/** The app's list view per context: device-local (core_local_setting), never synchronized. */
class TaskViewSettings(private val settings: LocalSettingsDao) {
    fun observe(contextId: String): Flow<TaskView> =
        combine(settings.observe(groupKey(contextId)), settings.observe(sortKey(contextId)), settings.observe(todayKey(contextId))) { group, sort, today ->
            TaskView(group == ON, TaskSort.of(sort), today == ON)
        }.distinctUntilChanged()

    suspend fun get(contextId: String) =
        TaskView(settings.get(groupKey(contextId)) == ON, TaskSort.of(settings.get(sortKey(contextId))), settings.get(todayKey(contextId)) == ON)

    suspend fun save(contextId: String, view: TaskView) {
        if (view.groupByPriority) settings.put(LocalSetting(groupKey(contextId), ON)) else settings.remove(groupKey(contextId))
        if (view.sort == TaskSort.Manual) settings.remove(sortKey(contextId)) else settings.put(LocalSetting(sortKey(contextId), view.sort.stored))
        if (view.todayOnly) settings.put(LocalSetting(todayKey(contextId), ON)) else settings.remove(todayKey(contextId))
    }

    companion object {
        private const val ON = "on"
        fun groupKey(contextId: String) = "tasks.group.$contextId"
        fun sortKey(contextId: String) = "tasks.sort.$contextId"
        fun todayKey(contextId: String) = "tasks.today.$contextId"
    }
}
