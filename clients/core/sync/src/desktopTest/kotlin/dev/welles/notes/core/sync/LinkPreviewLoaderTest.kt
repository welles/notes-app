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
import kotlin.time.Duration.Companion.hours
import kotlin.time.TestTimeSource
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
    private val time = TestTimeSource()

    private fun loader() = LinkPreviewLoader(ImageStore(dir.path), ServerCalls(credentials) { config ->
        KtorNotesApi(config, ClientInfo("test", "1"), HttpClient(MockEngine { request ->
            assertEquals("/api/link-preview", request.url.encodedPath)
            asked += request.url.parameters["url"]
            respond(
                """{"url":"$URL","title":"Titel","description":null,"image":null,"site":"example.org","neu":1}""", status,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }))
    }, time)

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
    fun a_page_without_preview_is_asked_for_again_after_an_hour_a_failure_at_once() = runTest {
        val loader = loader()
        status = HttpStatusCode.ServiceUnavailable
        assertNull(loader.load(URL))
        status = HttpStatusCode.NotFound
        assertNull(loader.load(URL))
        assertEquals(2, asked.size)
        assertNull(loader.load(URL))
        assertEquals(2, asked.size)
        time += 2.hours
        status = HttpStatusCode.OK
        assertEquals("Titel", loader.load(URL)?.title)
    }

    private companion object {
        const val URL = "https://example.org/a?b=1&c=ü#d"
    }
}
