package dev.welles.notes.app

import dev.welles.notes.core.data.Trash
import dev.welles.notes.core.data.TrashRestore
import dev.welles.notes.core.data.contextTrash
import dev.welles.notes.core.model.Contexts
import dev.welles.notes.feature.stickies.StickyTrash
import dev.welles.notes.feature.stickies.data.STICKY_TYPE
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

/** The app's trash with the Stickies app's real sources (same rules as the server's `TrashTests`). */
class TrashTest {
    private val t = TestDb()
    private val trash = Trash(t.store, listOf(StickyTrash, contextTrash(Contexts.TYPE)), t.clock)

    @AfterTest
    fun close() = t.close()

    private suspend fun entries() = trash.entries().first()

    @Test
    fun a_deleted_sticky_is_listed_with_its_context_and_comes_back() = runTest {
        t.contexts.ensureDefaultContext()
        val work = t.contexts.create("Arbeit")
        val id = t.stickies.create(work, "# Einkaufsliste\n- Milch")
        t.stickies.delete(id)

        val entry = entries().single()
        assertEquals(listOf(STICKY_TYPE, id, "Sticky", "Einkaufsliste", "Arbeit"), listOf(entry.entityType, entry.id, entry.kind, entry.title, entry.context))
        assertEquals(30, trash.daysLeft(entry.deletedAt))

        assertEquals(TrashRestore.Restored, trash.restore(STICKY_TYPE, id))
        assertFalse(t.stickies.get(id)!!.deleted)
        assertTrue(entries().isEmpty())
        assertEquals(TrashRestore.NotInTrash, trash.restore(STICKY_TYPE, id))
    }

    @Test
    fun restoring_into_a_deleted_context_brings_the_context_back_in_the_same_push() = runTest {
        t.contexts.ensureDefaultContext()
        val work = t.contexts.create("Arbeit")
        val id = t.stickies.create(work, "Notiz")
        t.stickies.delete(id)
        assertTrue(t.contexts.delete(work))
        assertEquals(listOf("Kontext", "Sticky"), entries().map { it.kind }.sorted())

        assertEquals(TrashRestore.Restored, trash.restore(STICKY_TYPE, id))
        assertFalse(assertNotNull(t.store.handler(Contexts.TYPE).get(work)).deleted)
        assertEquals(1, t.db.outboxDao().all().filter { it.entityId in setOf(id, work) }.map { it.batchId }.distinct().size)
        assertTrue(entries().isEmpty())
    }

    @Test
    fun empty_stickies_stay_out() = runTest {
        t.stickies.delete(t.stickies.create(Contexts.DEFAULT_ID, ""))
        val blank = t.stickies.create(Contexts.DEFAULT_ID, " \n\t")
        t.stickies.delete(blank)

        assertTrue(entries().isEmpty())
        assertEquals(TrashRestore.NotInTrash, trash.restore(STICKY_TYPE, blank))
    }

    @Test
    fun only_the_last_30_days_count() = runTest {
        val old = t.stickies.create(Contexts.DEFAULT_ID, "Alt")
        t.stickies.delete(old)
        t.clock.now += 29.days + 1.hours
        val recent = t.stickies.create(Contexts.DEFAULT_ID, "Neu")
        t.stickies.delete(recent)

        val shown = trash.entries() // one flow, as the screen keeps it: collected again later, it counts anew
        val list = shown.first()
        assertEquals(listOf("Neu", "Alt"), list.map { it.title })
        assertEquals(1, trash.daysLeft(list[1].deletedAt))

        t.clock.now += 23.hours + 1.minutes
        assertEquals(listOf("Neu"), shown.first().map { it.title })
        assertEquals(TrashRestore.NotInTrash, trash.restore(STICKY_TYPE, old))
        assertTrue(t.stickies.get(old)!!.deleted)
    }

    @Test
    fun the_first_line_is_a_short_title_as_on_the_server() {
        val cases = mapOf(
            "Einkauf" to "Einkauf", "\n\n## Titel  \nText" to "Titel", "- [ ] Milch" to "Milch", "" to "",
            "**Wichtig** morgen" to "**Wichtig** morgen", "-5 Grad" to "-5 Grad", "#hashtag" to "#hashtag",
            "> - [x] Erledigt" to "Erledigt", "1. Punkt" to "Punkt",
        )
        for ((text, expected) in cases) assertEquals(expected, Trash.firstLine(text), text)
        val long = Trash.firstLine("a".repeat(200))
        assertEquals(80, long.length)
        assertTrue(long.endsWith("…"))
    }
}
