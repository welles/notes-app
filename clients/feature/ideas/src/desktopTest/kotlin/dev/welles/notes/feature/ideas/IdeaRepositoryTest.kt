package dev.welles.notes.feature.ideas

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalRecord
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.feature.ideas.data.IDEA_TYPE
import dev.welles.notes.feature.ideas.data.IdeaAssist
import dev.welles.notes.feature.ideas.data.IdeaHandler
import dev.welles.notes.feature.ideas.data.IdeaHint
import dev.welles.notes.feature.ideas.data.IdeaHints
import dev.welles.notes.feature.ideas.data.IdeaRepository
import dev.welles.notes.feature.ideas.data.IdeaStates
import dev.welles.notes.feature.ideas.data.IdeasContextKind
import dev.welles.notes.feature.ideas.data.IdeasDatabase
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

fun testIdeasDatabase(): IdeasDatabase = Room.inMemoryDatabaseBuilder<IdeasDatabase>()
    .setDriver(BundledSQLiteDriver())
    .setQueryCoroutineContext(Dispatchers.IO)
    .build()

internal class TestClock(var now: Instant = Instant.parse("2026-12-14T10:00:00Z")) : Clock {
    override fun now() = now
}

class IdeaRepositoryTest {
    private val clock = TestClock()
    private val db = testIdeasDatabase()
    private val store = LocalStore(listOf(ContextHandler(db.contextDao(), IdeasContextKind), IdeaHandler(db.ideaDao())), db.outboxDao(), RoomTransactionRunner(db), clock)
    private val repo = IdeaRepository(db.ideaDao(), store, clock)
    private val contexts = ContextRepository(db.contextDao(), db.localSettingsDao(), store, IdeasContextKind)
    private val assistant = IdeaAssistant(repo, contexts)
    private val home = IdeasContextKind.defaultId

    @AfterTest
    fun close() = db.close()

    private suspend fun lastPush(): JsonObject = NotesJson.decodeFromString(JsonObject.serializer(), db.outboxDao().all().last().payload)

    @Test
    fun a_new_idea_is_living_and_last_touched_comes_first() = runTest {
        val a = repo.create(home, "Kräuterbeet")!!
        clock.now += 1.minutes
        val b = repo.create(home, "Regal im Flur", title = "  Regal  ")!!
        assertEquals(listOf(b, a), repo.observeLiving(home).first().map { it.id })
        assertEquals("Regal", repo.get(b)!!.title)
        assertEquals("Kräuterbeet", repo.get(a)!!.displayTitle)
        assertNull(repo.create(home, "   "))
    }

    /** As the server sends it after a care run (a pull, not a local write). */
    private suspend fun pulled(id: String, suggestions: String) {
        val data = NotesJson.decodeFromString(JsonObject.serializer(), db.ideaDao().get(id)!!.rawData)
        IdeaHandler(db.ideaDao()).put(LocalRecord(id, 7, false, JsonObject(data + ("suggestions" to NotesJson.parseToJsonElement(suggestions)))))
    }

    @Test
    fun hints_are_read_dismissed_on_both_sides_and_give_the_days_pick() = runTest {
        val a = repo.create(home, "Balkon")!!
        val b = repo.create(home, "Kräuter")!!
        pulled(a, """[{"type":"related","ideaId":"$b","reason":"weil"},{"type":"someday","ideaId":"$b"}]""")
        pulled(b, """[{"type":"related","ideaId":"$a"},{"type":"revisit","reason":"passt","day":"2026-12-14"}]""")
        assertEquals(listOf(IdeaHint(IdeaHints.RELATED, b, "weil", false, null), IdeaHint("someday", b, null, false, null)), repo.get(a)!!.hints)
        assertEquals(b to "passt", repo.revisit(home)?.let { (idea, hint) -> idea.id to hint.reason })

        repo.dismiss(a, IdeaHints.RELATED, b)
        assertEquals(listOf(true, false), repo.get(a)!!.hints.map { it.dismissed }, "the unknown kind stays as it is")
        assertEquals(listOf(true, false), repo.get(b)!!.hints.map { it.dismissed }, "the mirror too; the pick stays")
        // The whole idea goes out (as always); the server takes only the dismissals from the list.
        assertTrue(lastPush()["suggestions"].toString().contains("\"dismissed\":true"))

        repo.setState(b, IdeaStates.RELEASED)
        assertNull(repo.revisit(home), "only a living idea")
    }

    @Test
    fun saving_writes_only_what_changed_and_touches_the_idea() = runTest {
        val id = repo.create(home, "Text")!!
        val pushes = db.outboxDao().all().size
        repo.save(id, "", "Text")
        assertEquals(pushes, db.outboxDao().all().size, "nothing changed, nothing pushed")
        clock.now += 5.minutes
        repo.save(id, "Titel", "Text")
        val pushed = lastPush()
        assertEquals(JsonPrimitive("Titel"), pushed["title"])
        assertEquals(JsonPrimitive("2026-12-14T10:05:00.000Z"), pushed["touchedAt"])
        repo.save(id, " ", "Text")
        assertNull(repo.get(id)!!.title, "an empty title is none")
    }

    @Test
    fun appending_adds_a_paragraph() = runTest {
        val id = repo.create(home, "Erste Zeile\n")!!
        repo.append(id, "  Zweiter Gedanke ")
        assertEquals("Erste Zeile\n\nZweiter Gedanke", repo.get(id)!!.content)
    }

    @Test
    fun archived_ideas_leave_the_list() = runTest {
        val id = repo.create(home, "Idee")!!
        repo.setState(id, IdeaStates.IMPLEMENTED)
        assertTrue(repo.observeLiving(home).first().isEmpty())
        assertEquals(listOf(id), repo.observeArchived(home).first().map { it.id })
        repo.setState(id, null)
        assertEquals(listOf(id), repo.observeLiving(home).first().map { it.id })
    }

    @Test
    fun the_assistant_adds_to_the_idea_touched_last_among_matches() = runTest {
        contexts.ensureDefaultContext()
        val old = repo.create(home, "Gewürzregal aus Kiefer", title = "Gewürzregal")!!
        clock.now += 1.minutes
        val recent = repo.create(home, "Gewürzregal fürs Büro", title = "Gewürzregal Büro")!!
        assertEquals(recent, assistant.append("regal", "lieber aus Eiche").id)
        assertTrue(repo.get(recent)!!.content.endsWith("\n\nlieber aus Eiche"))
        assertFalse(repo.get(old)!!.content.contains("Eiche"))
        // An exact title wins over a newer one that only contains it.
        assertEquals(old, assistant.append("Gewürzregal", "Maße nehmen").id)
        // Words of the text count too.
        assertEquals(old, assistant.append("Kiefer", "x").id)
        assertFailsWith<AssistantException> { assistant.append("Teleskop", "x") }.also { assertTrue(it.notFound) }
        assertFailsWith<AssistantException> { assistant.append("Gewürzregal", " ") }
    }

    @Test
    fun said_ideas_ask_the_server_ai_to_clean_them_up_and_to_find_their_context() = runTest {
        repo.create(home, "getippt")
        assertNull(lastPush()["assist"])
        repo.create(home, "ähm gesagt", assist = listOf(IdeaAssist.TIDY))
        assertEquals("[\"tidy\"]", lastPush()["assist"].toString())
        assistant.create("Neue Idee aus Gemini", null)
        assertEquals("[\"tidy\",\"context\"]", lastPush()["assist"].toString())
        assistant.create("Für die Arbeit", "Privat")
        assertEquals("[\"tidy\"]", lastPush()["assist"].toString())
        // Corrected here before it was sent: the creation must not ask to clean up what was corrected.
        val said = repo.create(home, "ähm Vogelhaus", assist = listOf(IdeaAssist.TIDY, IdeaAssist.CONTEXT))!!
        repo.save(said, "", "Vogelhaus aus Holz")
        assertEquals(kotlinx.serialization.json.JsonNull, lastPush()["assist"])
    }

    @Test
    fun claude_only_works_on_an_idea_the_server_has_as_shown() = runTest {
        val id = repo.create(home, "Kräuterbeet")!!
        assertNull(repo.serverVersion(id)) // made here, not sent yet
        val sent = db.outboxDao().all().single()
        store.completePush(IDEA_TYPE, id, sent.modifiedAt, dev.welles.notes.core.model.SyncEnvelope(IDEA_TYPE, id, 12, false,
            NotesJson.decodeFromString(JsonObject.serializer(), sent.payload)))
        assertEquals(12L, repo.serverVersion(id))
        repo.save(id, "", "Kräuterbeet auf dem Balkon")
        assertNull(repo.serverVersion(id)) // typed on: not on the server yet
    }

    @Test
    fun the_assistant_writes_into_a_named_context() = runTest {
        val idea = assistant.create("Neue Idee aus Gemini", null)
        assertEquals(home, idea.contextId)
        assertEquals("Privat", assistant.contextName(idea.contextId))
        assertFailsWith<AssistantException> { assistant.create("x", "Mond") }.also { assertTrue(it.notFound) }
        assertFailsWith<AssistantException> { assistant.create(" ", null) }
    }

    @Test
    fun deleted_ideas_come_back() = runTest {
        val id = repo.create(home, "Idee")!!
        repo.delete(id)
        assertTrue(repo.observeLiving(home).first().isEmpty())
        repo.restore(id)
        assertEquals(listOf(id), repo.observeLiving(home).first().map { it.id })
    }

    @Test
    fun the_editor_creates_once_under_its_id_and_keeps_the_text_as_typed() = runTest {
        val id = "019a9c00-0000-7000-8000-0000000000e1"
        assertFalse(repo.edit(id, home, "" to "", "", "  "))
        assertTrue(repo.edit(id, home, "" to "", "", "Erste Zeile\n"))
        assertEquals("Erste Zeile\n", repo.get(id)!!.content)
        // A save that was cut off after writing is repeated with the old base: no second idea.
        assertTrue(repo.edit(id, home, "" to "", "", "Erste Zeile\nzweite"))
        assertEquals(listOf(id), repo.observeLiving(home).first().map { it.id })
        assertEquals("Erste Zeile\nzweite", repo.get(id)!!.content)
    }

    @Test
    fun a_field_not_touched_in_the_editor_keeps_a_change_from_elsewhere() = runTest {
        val id = repo.create(home, "Text")!!
        // Elsewhere (sync): a title arrives while the editor, which stored ("", "Text"), is typing in the text.
        store.change(IDEA_TYPE, id, mapOf("title" to JsonPrimitive("Gewürzregal")))
        repo.save(id, "", "Text und mehr", base = "" to "Text")
        assertEquals("Gewürzregal", repo.get(id)!!.title)
        assertEquals("Text und mehr", repo.get(id)!!.content)
        // And the other way round: only the title edited, a new text from elsewhere stays.
        store.change(IDEA_TYPE, id, mapOf("content" to JsonPrimitive("Neu von anderswo")))
        repo.save(id, "Regal", "Text und mehr", base = "Gewürzregal" to "Text und mehr")
        assertEquals("Regal", repo.get(id)!!.title)
        assertEquals("Neu von anderswo", repo.get(id)!!.content)
    }

    @Test
    fun text_is_capped_like_on_the_server() = runTest {
        val id = repo.create(home, "x")!!
        repo.append(id, "y".repeat(IdeaRepository.MAX_CONTENT))
        assertEquals(IdeaRepository.MAX_CONTENT, repo.get(id)!!.content.length)
    }
}
