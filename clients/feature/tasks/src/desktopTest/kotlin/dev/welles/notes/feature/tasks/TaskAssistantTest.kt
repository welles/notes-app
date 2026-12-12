package dev.welles.notes.feature.tasks

import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.feature.tasks.data.TaskHandler
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.feature.tasks.data.TasksContextKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class MatchingTest {
    private val titles = listOf("Zahnarzt anrufen", "Milch kaufen", "Hafermilch kaufen", "Steuererklärung abgeben", "Müll rausbringen")

    private fun find(q: String) = Matching.find(q, titles) { it }

    @Test
    fun exact_ignoring_case_umlauts_and_punctuation() {
        assertEquals(Match.Found("Milch kaufen"), find("milch KAUFEN!"))
        assertEquals(Match.Found("Müll rausbringen"), find("mull rausbringen"))
        // The exact hit wins over the longer one containing it.
        assertEquals(Match.Found("Milch kaufen"), find("Milch kaufen"))
    }

    @Test
    fun part_of_the_title() {
        assertEquals(Match.Found("Zahnarzt anrufen"), find("Zahnarzt"))
        assertEquals(Match.Found("Steuererklärung abgeben"), find("steuererklärung"))
        // Whole words: "milch" is the word in "Milch kaufen", only part of one in "Hafermilch kaufen".
        assertEquals(Match.Found("Milch kaufen"), find("milch"))
        assertEquals(Match.Ambiguous(listOf("Milch kaufen", "Hafermilch kaufen")), find("kaufen"))
    }

    @Test
    fun a_short_title_does_not_swallow_a_longer_query() {
        val short = listOf("an", "Zahn", "See")
        assertEquals(Match.None, Matching.find("Zahnarzt anrufen", short) { it })
        assertEquals(Match.None, Matching.find("Tee", short) { it }) // no typo allowance in very short names
        assertEquals(Match.Found("Zahn"), Matching.find("Zahn putzen", short) { it })
    }

    @Test
    fun small_typos() {
        assertEquals(Match.Found("Zahnarzt anrufen"), find("Zanarzt anrufen"))
        assertEquals(Match.None, find("Auto waschen"))
        assertEquals(Match.None, find("  "))
        assertEquals(3, Matching.distance("kitten", "sitting"))
    }
}

class TaskAssistantTest {
    private val db = testTasksDatabase()
    private val store = LocalStore(listOf(ContextHandler(db.contextDao(), TasksContextKind), TaskHandler(db.taskDao())), db.outboxDao(), RoomTransactionRunner(db))
    private val repo = TaskRepository(db.taskDao(), store)
    private val contexts = ContextRepository(db.contextDao(), db.localSettingsDao(), store, TasksContextKind)
    private val assistant = TaskAssistant(repo, contexts)

    @AfterTest
    fun close() = db.close()

    @Test
    fun create_in_active_or_named_context() = runTest {
        contexts.ensureDefaultContext()
        val work = contexts.create("Arbeit")
        contexts.setActive(work)

        val a = assistant.create("Bericht schreiben", 1, null)
        assertEquals(work, a.contextId)
        assertEquals(1, a.priority)
        val b = assistant.create("Zahnarzt", null, "privat")
        assertEquals(TasksContextKind.defaultId, b.contextId)
        assertEquals(null, assistant.create("Ohne", 0, null).priority) // 0 = none, as listed
        assertEquals(500, assistant.create("x".repeat(600), null, null).title.length) // what the server takes
        assertEquals("Privat", assistant.contextName(b.contextId))

        assertFailsWith<AssistantException> { assistant.create("x", 5, null) }
        assertFailsWith<AssistantException> { assistant.create(" ", null, null) }
        val e = assertFailsWith<AssistantException> { assistant.create("x", null, "Urlaub") }
        assertTrue(e.notFound)
    }

    @Test
    fun day_and_priority_in_the_title_count() = runTest {
        contexts.ensureDefaultContext()
        // One fixed day for the assistant and the expectation (no midnight in between).
        val fixed = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.parse("2026-12-08T12:00:00Z") }
        val assistant = TaskAssistant(repo, contexts, TaskDates(fixed) { kotlinx.datetime.TimeZone.UTC })
        val t = assistant.create("Zahnarzt anrufen morgen p2", null, null)
        assertEquals("Zahnarzt anrufen", t.title)
        assertEquals(kotlinx.datetime.LocalDate(2026, 12, 9), t.dueDate)
        assertEquals(2, t.priority)
        // The server's AI reads it once more.
        assertEquals("Zahnarzt anrufen morgen p2", t.input)
        assertTrue(t.inputPending)
        // A priority given apart wins over one in the title, also in what the AI reads.
        val s = assistant.create("Steuer p1", 1, null)
        assertEquals(1, s.priority)
        assertEquals("Steuer", s.title)
        assertEquals("P1 Steuer", s.input)
        // Another P-word stays part of the title.
        val v = assistant.create("P1 und P2 vergleichen", 3, null)
        assertEquals(3, v.priority)
        assertEquals("P1 und P2 vergleichen", v.title)
        assertEquals("P1 und P2 vergleichen", assistant.create("P1 und P2 vergleichen", 2, null).title)
        assertEquals("P1 und P2 vergleichen", assistant.create("P1 und P2 vergleichen", 1, null).title)
        assertFailsWith<AssistantException> { assistant.create(" ", 1, null) }
        // Nothing left as a title: the priority given is not lost.
        val m = assistant.create("Morgen", 1, null)
        assertEquals("Morgen", m.title)
        assertEquals(1, m.priority)
    }

    @Test
    fun list_and_complete() = runTest {
        contexts.ensureDefaultContext()
        val work = contexts.create("Arbeit")
        assistant.create("Milch kaufen", null, null)
        assistant.create("Hafermilch kaufen", null, null)
        assistant.create("Bericht", null, "Arbeit")

        assertEquals(setOf("Milch kaufen", "Hafermilch kaufen"), assistant.list(null).map { it.title }.toSet())
        assertEquals(listOf("Bericht"), assistant.list("arbeit").map { it.title })

        val ambiguous = assertFailsWith<AssistantException> { assistant.complete("kaufen", null) }
        assertTrue(!ambiguous.notFound && "Hafermilch kaufen\" (Privat)" in ambiguous.message!!)

        // Without a context: looked up in all of them; completed right away.
        val done = assistant.complete("bericht", null)
        assertNotNull(done.completedAt)
        assertEquals(work, done.contextId)
        assertTrue(assistant.list("Arbeit").isEmpty())

        assertIs<AssistantException>(runCatching { assistant.complete("Bericht", null) }.exceptionOrNull())
        assertEquals("Milch kaufen", assistant.complete("Milch kaufen", "Privat").title)
    }
}
