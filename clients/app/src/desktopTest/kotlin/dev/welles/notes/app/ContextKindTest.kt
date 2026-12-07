package dev.welles.notes.app

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.CaptureTargets
import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.EntityActions
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.LocalRecord
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.data.resolve
import dev.welles.notes.core.data.str
import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.model.Contexts
import dev.welles.notes.core.sync.SyncEngine
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

/** Test handler for any context-scoped type, kept in memory. */
private class ScopedHandler(override val entityType: String, override val contextType: String?) : LocalEntityHandler {
    val rows = mutableMapOf<String, LocalRecord>()
    override val contextScoped = contextType != null
    override suspend fun get(id: String) = rows[id]
    override suspend fun put(record: LocalRecord) { rows[record.id] = record }
    override suspend fun idsInContext(contextId: String) = rows.values.filter { !it.deleted && it.contextId == contextId }.map { it.id }
    override suspend fun deleteAllExcept(keep: List<String>) { rows.keys.retainAll(keep.toSet()) }
}

/** An app with its own kind of contexts (like Aufgaben with `tasks.context`) in its own database. */
class ContextKindTest {
    private val kind = ContextKind("tasks.context", "019a0000-0000-7000-8000-0000000000a1")
    private val db: NotesDatabase = Room.inMemoryDatabaseBuilder<NotesDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
    private val tx = RoomTransactionRunner(db)
    private val tasks = ScopedHandler("tasks.task", kind.type)
    /** Scoped to the shared contexts: must not count for the tasks contexts. */
    private val foreign = ScopedHandler("test.foreign", Contexts.TYPE)
    private val store = LocalStore(listOf(ContextHandler(db.contextDao(), kind), tasks, foreign), db.outboxDao(), tx, FixedClock())
    private val contexts = ContextRepository(db.contextDao(), db.localSettingsDao(), store, kind)
    private val actions = EntityActions(store, CaptureTargets(emptyList()), contexts)

    @AfterTest
    fun close() = db.close()

    private suspend fun task(ctx: String) = store.create(tasks.entityType, jsonOf("contextId" to ctx, "title" to "t"))

    @Test
    fun default_context_has_the_kinds_type_and_id() = runTest {
        contexts.ensureDefaultContext()

        val list = contexts.contexts.first()
        assertEquals(listOf(kind.defaultId), list.map { it.id })
        assertTrue(list.single().isDefault)
        assertEquals("Privat", list.single().name)
        assertNull(db.contextDao().get(Contexts.DEFAULT_ID))
        assertEquals(kind.defaultId, contexts.activeIdOrDefault())
        // Created locally only, never pushed.
        assertTrue(db.outboxDao().all().isEmpty())
    }

    @Test
    fun new_contexts_are_written_with_the_kinds_type() = runTest {
        contexts.ensureDefaultContext()
        val work = contexts.create("Arbeit")

        assertEquals(listOf(kind.type), db.outboxDao().all().map { it.entityType })
        assertEquals("Arbeit", store.handler(kind.type).get(work)!!.data.str("name"))
        assertFalse(contexts.contexts.first().single { it.id == work }.isDefault)
    }

    @Test
    fun deleted_active_context_falls_back_to_the_kinds_default() = runTest {
        contexts.ensureDefaultContext()
        val work = contexts.create("Arbeit")
        contexts.setActive(work)
        val record = store.handler(kind.type).get(work)!!
        store.handler(kind.type).put(record.copy(deleted = true))

        contexts.checkActiveStillExists()

        assertEquals(kind.defaultId, contexts.activeIdOrDefault())
        assertEquals(kind.defaultId, contexts.active.first()?.id)
        assertEquals("Arbeit", contexts.fallbackNotice.first())
        assertEquals(kind.defaultId, contexts.contexts.first().resolve(work)?.id)
    }

    @Test
    fun counts_and_moves_only_entities_scoped_to_this_kind() = runTest {
        contexts.ensureDefaultContext()
        val work = contexts.create("Arbeit")
        task(work)
        store.create(foreign.entityType, jsonOf("contextId" to work))

        assertEquals(1, contexts.countIn(work))
        assertFalse(contexts.delete(work))
        assertFalse(contexts.delete(kind.defaultId))

        actions.moveAll(work, kind.defaultId)
        assertEquals(1, contexts.countIn(kind.defaultId))
        assertEquals(1, foreign.idsInContext(work).size, "entities of other kinds stay")
        assertTrue(contexts.delete(work))
    }

    @Test
    fun full_resync_keeps_the_kinds_default() = runTest {
        contexts.ensureDefaultContext()
        store.clearForFullResync()
        assertEquals(kind.defaultId, db.contextDao().get(kind.defaultId)?.id)
    }

    @Test
    fun the_kinds_contexts_are_pushed_before_their_content() = runTest {
        contexts.ensureDefaultContext()
        repeat(3) { task(kind.defaultId) }
        val ctx = contexts.create("Reise")
        task(ctx)
        val server = FakeServer(listOf(kind.type, tasks.entityType))

        SyncEngine(store, db.outboxDao(), db.syncStateDao(), tx, emptyList(), maxPushSize = 2).sync(server)

        assertEquals(kind.type, server.pushes.first().first().entityType)
    }
}

/** The shared kind keeps today's behaviour. */
class CoreContextKindTest {
    private val t = TestDb()

    @AfterTest
    fun close() = t.close()

    @Test
    fun core_kind_is_the_default() = runTest {
        assertEquals(ContextKind(Contexts.TYPE, Contexts.DEFAULT_ID, Contexts.DEFAULT_NAME), t.contexts.kind)
        t.contexts.ensureDefaultContext()
        val default = t.contexts.contexts.first().single()
        assertEquals(Contexts.DEFAULT_ID, default.id)
        assertTrue(default.isDefault)
        assertEquals(Contexts.TYPE, t.store.handler(Contexts.TYPE).entityType)
        // Stickies are scoped to the shared contexts.
        assertEquals(Contexts.TYPE, t.stickyHandler.contextType)
        assertEquals(listOf(t.stickyHandler), t.contexts.scopedHandlers)
    }
}
