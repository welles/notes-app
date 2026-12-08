package dev.welles.notes.core.sync

import dev.welles.notes.core.model.ImageRef
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ImageLoaderTest {
    private val dir = createTempDirectory("notes-images").toFile()
    private val store = ImageStore(dir.path)
    private val config = ServerConfig("https://notes.example", "id", "secret")
    private val credentials = object : CredentialStore {
        override suspend fun load() = config
        override suspend fun save(config: ServerConfig) = Unit
        override suspend fun clear() = Unit
    }
    private val requests = mutableListOf<String>()
    private val headers = mutableListOf<Set<String>>()

    @AfterTest
    fun close() {
        dir.deleteRecursively()
    }

    private fun engine(handler: (String) -> Triple<HttpStatusCode, ByteArray, Map<String, String>>) = MockEngine { request ->
        requests += request.url.toString()
        headers += request.headers.names()
        val (status, body, extra) = handler(request.url.toString())
        respond(body, status, headersOf(*extra.map { (k, v) -> k to listOf(v) }.toTypedArray()))
    }

    private fun image(bytes: ByteArray) = Triple(HttpStatusCode.OK, bytes, mapOf(HttpHeaders.ContentType to "image/png"))

    @Test
    fun uploaded_images_come_from_the_server_once_then_from_the_device() = runTest {
        val bytes = "png".encodeToByteArray()
        val ref = ImageRef(sha256Hex(bytes), "png")
        val loader = ImageLoader(store, credentials, { KtorNotesApi(it, ClientInfo("test", "1"), HttpClient(engine { image(bytes) })) })

        assertContentEquals(bytes, loader.load(ref.toString()))
        assertContentEquals(bytes, loader.load(ref.toString()))

        assertEquals(listOf("https://notes.example/api/images/${ref.fileName}"), requests)
        assertTrue("CF-Access-Client-Id" in headers.single())
        assertContentEquals(bytes, store.read(ref))
    }

    @Test
    fun web_images_never_get_the_access_headers_and_are_cached() = runTest {
        val bytes = "jpg".encodeToByteArray()
        val loader = ImageLoader(store, credentials, { error("no server") }, HttpClient(engine { image(bytes) }))

        assertContentEquals(bytes, loader.load("https://example.org/a.jpg"))
        assertContentEquals(bytes, loader.load("https://example.org/a.jpg"))
        assertContentEquals(bytes, loader.cached("https://example.org/a.jpg"))

        assertEquals(1, requests.size)
        assertTrue(headers.single().none { it.startsWith("CF-") || it.startsWith("Notes-") })
    }

    @Test
    fun redirects_are_followed_only_to_https() = runTest {
        val bytes = "gif".encodeToByteArray()
        val loader = ImageLoader(store, credentials, { error("no server") }, HttpClient(engine { url ->
            when (url) {
                "https://example.org/a" -> Triple(HttpStatusCode.Found, ByteArray(0), mapOf(HttpHeaders.Location to "/b"))
                "https://example.org/b" -> image(bytes)
                "https://example.org/insecure" -> Triple(HttpStatusCode.Found, ByteArray(0), mapOf(HttpHeaders.Location to "http://example.org/b"))
                else -> Triple(HttpStatusCode.NotFound, ByteArray(0), emptyMap())
            }
        }))

        assertContentEquals(bytes, loader.load("https://example.org/a"))
        assertNull(loader.load("https://example.org/insecure"))
        assertNull(loader.load("http://example.org/b"))
        assertEquals(listOf("https://example.org/a", "https://example.org/b", "https://example.org/insecure"), requests)
    }

    @Test
    fun anything_but_an_image_within_the_limit_is_refused() = runTest {
        val loader = ImageLoader(store, credentials, { error("no server") }, HttpClient(engine { url ->
            when (url) {
                "https://example.org/page" -> Triple(HttpStatusCode.OK, "<html>".encodeToByteArray(), mapOf(HttpHeaders.ContentType to "text/html"))
                else -> image(ByteArray((MAX_IMAGE_BYTES + 1).toInt()))
            }
        }))

        assertNull(loader.load("https://example.org/page"))
        assertNull(loader.load("https://example.org/huge.png"))
    }

    @Test
    fun a_server_image_that_is_not_what_its_name_says_is_not_kept() = runTest {
        val ref = ImageRef(sha256Hex("echt".encodeToByteArray()), "png")
        val loader = ImageLoader(store, credentials, { KtorNotesApi(it, ClientInfo("test", "1"), HttpClient(engine { image("falsch".encodeToByteArray()) })) })

        assertNull(loader.load(ref.toString()))
        assertNull(store.read(ref))
    }
}
