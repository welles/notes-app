package dev.welles.notes.feature.ideas

import dev.welles.notes.feature.ideas.data.Idea
import dev.welles.notes.feature.ideas.data.shuffledBy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IdeaShuffleTest {
    private val ideas = (10..49).map { Idea("019a0000-0000-7000-8000-0000000000$it", "c", "Idee $it", "", null, null, "") }

    @Test
    fun the_same_day_keeps_the_order_whatever_order_the_ideas_come_in() {
        val order = ideas.shuffledBy("2026-12-26")
        assertEquals(ideas.toSet(), order.toSet())
        assertEquals(order, ideas.reversed().shuffledBy("2026-12-26"))
    }

    @Test
    fun a_removed_idea_leaves_the_others_in_place() {
        val order = ideas.shuffledBy("2026-12-26")
        assertEquals(order - ideas[7], (ideas - ideas[7]).shuffledBy("2026-12-26"))
    }

    @Test
    fun every_day_has_another_order_not_only_a_rotated_one() {
        val days = (10..29).map { ideas.shuffledBy("2026-12-$it") }
        assertEquals(days.size, days.toSet().size)
        // Different ideas follow the first one on different days.
        val next = days.map { it[(it.indexOf(ideas[0]) + 1) % it.size].id }.toSet()
        assertTrue(next.size > 5, "$next")
        assertTrue(days.map { it.first().id }.toSet().size > 5)
    }
}
