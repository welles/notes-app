package dev.welles.notes.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

class LinkPreviewLoaderTest {
    private val dir = createTempDirectory("notes-previews").toFile()
    private val credentials = object : CredentialStore {
        override suspend fun load() = ServerConfig("https://notes.example", "id", "secret")
        override suspend fun save(config: ServerConfig) = Unit
        override suspend fun clear() = Unit
    }
    private val asked = mutableListOf<String?>()
    private var status = HttpStatusCode.OK
    private var title = "Titel"
    private var now = Instant.parse("2026-12-27T12:00:00Z")
    private val clock = object : Clock {
        override fun now() = now
    }

    private fun loader() = LinkPreviewLoader(ImageStore(dir.path), ServerCalls(credentials) { config ->
        KtorNotesApi(config, ClientInfo("test", "1"), HttpClient(MockEngine { request ->
            assertEquals("/api/link-preview", request.url.encodedPath)
            asked += request.url.parameters["url"]
            respond(
                """{"url":"$URL","title":"$title","description":null,"image":null,"site":"example.org","neu":1}""", status,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }))
    }, clock)

    @AfterTest
    fun close() {
        dir.deleteRecursively()
    }

    @Test
    fun a_preview_is_asked_for_once_and_stays_on_the_device() = runTest {
        val first = loader()
        assertNull(first.known(URL))
        assertEquals("Titel", first.load(URL)?.title)
        assertEquals("Titel", first.known(URL)?.title)
        first.load(URL)
        assertEquals(listOf<String?>(URL), asked)

        status = HttpStatusCode.ServiceUnavailable
        assertEquals("Titel", loader().load(URL)?.title) // the next run, server gone
        assertEquals(1, asked.size)
    }

    @Test
    fun a_page_without_preview_is_asked_for_again_after_a_while_a_failure_at_once() = runTest {
        val loader = loader()
        status = HttpStatusCode.ServiceUnavailable
        assertNull(loader.load(URL))
        status = HttpStatusCode.NotFound
        assertNull(loader.load(URL))
        assertEquals(2, asked.size)
        assertNull(loader.load(URL))
        assertEquals(2, asked.size)
        now += 6.minutes
        status = HttpStatusCode.OK
        assertEquals("Titel", loader.load(URL)?.title)
    }

    @Test
    fun an_old_preview_is_replaced_but_kept_while_the_server_has_no_better_one() = runTest {
        loader().load(URL)
        now += 8.days
        title = "Neu"
        val next = loader()
        for (failing in listOf(HttpStatusCode.ServiceUnavailable, HttpStatusCode.NotFound)) {
            status = failing
            assertEquals("Titel", next.load(URL)?.title)
        }
        now += 6.minutes
        status = HttpStatusCode.OK
        assertEquals("Titel", next.stored(URL)?.title)
        assertEquals("Neu", next.load(URL)?.title)
        assertEquals("Neu", loader().stored(URL)?.title)
    }

    private companion object {
        const val URL = "https://example.org/a?b=1&c=ü#d"
    }
}
