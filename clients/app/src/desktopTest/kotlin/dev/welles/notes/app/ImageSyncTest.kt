package dev.welles.notes.app

import dev.welles.notes.core.model.Contexts
import dev.welles.notes.core.model.ImageRef
import dev.welles.notes.core.model.PushEnvelope
import dev.welles.notes.core.sync.ApiException
import dev.welles.notes.core.sync.ImageStore
import dev.welles.notes.core.sync.NotesApi
import dev.welles.notes.core.sync.SyncEngine
import dev.welles.notes.core.sync.sha256Hex
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ImageSyncTest {
    private val t = TestDb()
    private val dir = createTempDirectory("notes-images").toFile()
    private val images = ImageStore(dir.path)
    private val fake = FakeServer().apply { capabilities = capabilities + "images" }
    private val log = mutableListOf<String>()
    private val stored = mutableMapOf<ImageRef, ByteArray>()
    private var refuse: Int? = null
    private var offline = false
    private val broken = mutableSetOf<ImageRef>()

    private val api = object : NotesApi by fake {
        override suspend fun putImage(ref: ImageRef, bytes: ByteArray) {
            if (offline) throw ApiException.Network(RuntimeException("offline"))
            refuse?.let { throw ApiException.Http(it, "") }
            if (ref in broken) throw ApiException.Http(500, "")
            log += "image"
            stored[ref] = bytes
        }

        override suspend fun push(changes: List<PushEnvelope>) = fake.push(changes).also { log += "push" }
    }

    private fun engine() = SyncEngine(t.store, t.db.outboxDao(), t.db.syncStateDao(), t.tx, images = images)

    private suspend fun newImage(content: String): ImageRef {
        val bytes = content.encodeToByteArray()
        return ImageRef(sha256Hex(bytes), "webp").also { images.add(it, bytes) }
    }

    @AfterTest
    fun close() {
        t.close()
        dir.deleteRecursively()
    }

    @Test
    fun images_are_uploaded_before_the_text_that_refers_to_them() = runTest {
        val ref = newImage("bild")
        t.stickies.create(Contexts.DEFAULT_ID, "![]($ref)")

        engine().sync(api)

        assertEquals(listOf("image", "push"), log)
        assertContentEquals("bild".encodeToByteArray(), stored[ref])
        assertTrue(images.pending().isEmpty())
        assertContentEquals("bild".encodeToByteArray(), images.read(ref))
    }

    @Test
    fun an_older_server_gets_no_images_and_they_wait() = runTest {
        fake.capabilities = listOf("sync.v1")
        val ref = newImage("später")
        t.stickies.create(Contexts.DEFAULT_ID, "![]($ref)")

        engine().sync(api)

        assertEquals(listOf("push"), log)
        assertEquals(listOf(ref), images.pending())
    }

    @Test
    fun a_server_error_leaves_the_image_for_later_but_pushes_the_text() = runTest {
        val ref = newImage("kaputt")
        t.stickies.create(Contexts.DEFAULT_ID, "![]($ref)")
        refuse = 503

        engine().sync(api)

        assertEquals(listOf("push"), log)
        assertEquals(listOf(ref), images.pending())
    }

    @Test
    fun a_refused_image_is_not_tried_again() = runTest {
        val ref = newImage("zu groß")
        refuse = 413

        engine().sync(api)
        refuse = null
        engine().sync(api)

        assertTrue(images.pending().isEmpty())
        assertTrue(ref !in stored)
    }

    @Test
    fun rate_limits_and_access_trouble_keep_the_image() = runTest {
        val ref = newImage("gleich")
        for (status in listOf(401, 403, 408, 429)) {
            refuse = status
            engine().sync(api)
            assertEquals(listOf(ref), images.pending(), "HTTP $status")
        }
    }

    @Test
    fun a_lost_connection_during_the_upload_still_pushes_the_text() = runTest {
        val ref = newImage("funkloch")
        t.stickies.create(Contexts.DEFAULT_ID, "![]($ref)")
        offline = true

        engine().sync(api)

        assertEquals(listOf("push"), log)
        assertEquals(listOf(ref), images.pending())
    }

    @Test
    fun an_image_the_server_fails_on_does_not_hold_up_the_others() = runTest {
        val a = newImage("a")
        val b = newImage("b")
        val first = minOf(a, b, compareBy { it.fileName })
        broken += first

        engine().sync(api)

        assertEquals(listOf(first), images.pending())
        assertTrue((if (first == a) b else a) in stored)
    }
}
