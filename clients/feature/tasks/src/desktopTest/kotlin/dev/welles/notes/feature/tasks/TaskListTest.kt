package dev.welles.notes.feature.tasks

import dev.welles.notes.feature.tasks.data.Task
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TaskListTest {
    private fun task(id: String, title: String, priority: Int? = null, position: Double = 0.0, createdAt: String = "2026-12-0${id.last()}T10:00:00.000Z") =
        Task(id, "ctx", title, null, priority, position, null, null, createdAt)

    private val tasks = listOf(
        task("t1", "Zahnarzt", priority = 2, position = 3.0),
        task("t2", "äpfel kaufen", priority = null, position = 1.0),
        task("t3", "Bericht", priority = 1, position = 2.0),
        task("t4", "Auto", priority = 2, position = 0.0),
    )

    private fun List<TaskGroup>.titles() = map { g -> g.title to g.tasks.map { it.title } }

    @Test
    fun sorts() {
        assertEquals(listOf("Auto", "äpfel kaufen", "Bericht", "Zahnarzt"), TaskList.sorted(tasks, TaskSort.Manual).map { it.title })
        assertEquals(listOf("Auto", "Bericht", "äpfel kaufen", "Zahnarzt"), TaskList.sorted(tasks, TaskSort.Newest).map { it.title })
        assertEquals(listOf("Zahnarzt", "äpfel kaufen", "Bericht", "Auto"), TaskList.sorted(tasks, TaskSort.Oldest).map { it.title })
        // Umlauts sort with their base letter, case does not matter.
        assertEquals(listOf("äpfel kaufen", "Auto", "Bericht", "Zahnarzt"), TaskList.sorted(tasks, TaskSort.Alphabetical).map { it.title })
    }

    @Test
    fun groups_by_priority_highest_first_none_last() {
        val groups = TaskList.arrange(tasks, TaskView(groupByPriority = true, sort = TaskSort.Manual))
        assertEquals(
            listOf(
                "Priorität 1" to listOf("Bericht"),
                "Priorität 2" to listOf("Auto", "Zahnarzt"),
                "Ohne Priorität" to listOf("äpfel kaufen"),
            ),
            groups.titles(),
        )
        val flat = TaskList.arrange(tasks, TaskView(groupByPriority = false, sort = TaskSort.Alphabetical))
        assertEquals(1, flat.size)
        assertNull(flat.single().title)
        assertEquals(emptyList(), TaskList.arrange(emptyList(), TaskView()))
    }

    @Test
    fun drags_stay_within_their_group() {
        val groups = TaskList.arrange(tasks, TaskView(groupByPriority = true))
        val moved = TaskList.move(groups, "t1", "t4")
        assertEquals(listOf("Zahnarzt", "Auto"), moved[1].tasks.map { it.title })
        // Across groups: nothing moves.
        assertEquals(groups, TaskList.move(groups, "t3", "t2"))
        assertEquals(null to "t4", TaskList.neighbours(moved, "t1"))
        assertEquals("t1" to null, TaskList.neighbours(moved, "t4"))
        assertEquals(null to null, TaskList.neighbours(moved, "t3"))
        assertNull(TaskList.neighbours(moved, "missing"))
    }

    @Test
    fun sort_values_are_stable() {
        assertEquals(listOf("manual", "newest", "oldest", "az"), TaskSort.entries.map { it.stored })
        assertEquals(TaskSort.Manual, TaskSort.of(null))
        assertEquals(TaskSort.Manual, TaskSort.of("unknown"))
        assertEquals(TaskSort.Alphabetical, TaskSort.of("az"))
    }
}
