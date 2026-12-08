package dev.welles.notes.core.sync

import dev.welles.notes.core.model.ImageRef
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.URLBuilder
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/** Largest image the clients store, upload or fetch (the server's limit). */
const val MAX_IMAGE_BYTES = 10L * 1024 * 1024

/**
 * The images on this device, in [root]: uploaded ones by their name (`<sha256>.<ext>`, see [ImageRef]), a marker in
 * `pending/` for every one still to upload, and a cache of images from the web in `external/`.
 */
class ImageStore(root: String) {
    private val fs = SystemFileSystem
    private val dir = Path(root)
    private val pendingDir = Path(dir, "pending")
    private val externalDir = Path(dir, "external")

    /** A new image of this device: kept here and uploaded with the next sync. */
    suspend fun add(ref: ImageRef, bytes: ByteArray) = io {
        write(file(ref), bytes)
        write(Path(pendingDir, ref.fileName), ByteArray(0))
    }

    /** The image's bytes, null when this device does not have it (yet). */
    suspend fun read(ref: ImageRef): ByteArray? = io { readOrNull(file(ref)) }

    /** Stores an image fetched from the server. */
    suspend fun put(ref: ImageRef, bytes: ByteArray) = io { write(file(ref), bytes) }

    /** Images still to upload. */
    suspend fun pending(): List<ImageRef> = io {
        if (!fs.exists(pendingDir)) emptyList() else fs.list(pendingDir).mapNotNull { ImageRef.parseFileName(it.name) }.sortedBy { it.fileName }
    }

    /** The server has [ref] (or refused it for good): no more uploads. */
    suspend fun uploaded(ref: ImageRef) = io { fs.delete(Path(pendingDir, ref.fileName), mustExist = false) }

    /** A cached image from the web; [key] identifies its address. */
    suspend fun readExternal(key: String): ByteArray? = io { readOrNull(Path(externalDir, key)) }

    /** Caches an image from the web; the cache is emptied whenever it grows beyond [MAX_EXTERNAL_CACHE]. */
    suspend fun putExternal(key: String, bytes: ByteArray) = io {
        if (fs.exists(externalDir)) {
            val files = fs.list(externalDir)
            // Files still being written (`.…tmp`) belong to other downloads.
            if (files.sumOf { fs.metadataOrNull(it)?.size ?: 0 } + bytes.size > MAX_EXTERNAL_CACHE)
                files.filterNot { it.name.startsWith(".") }.forEach { fs.delete(it, mustExist = false) }
        }
        write(Path(externalDir, key), bytes)
    }

    private fun file(ref: ImageRef) = Path(dir, ref.fileName)

    private fun readOrNull(path: Path): ByteArray? =
        if (!fs.exists(path)) null else runCatching { fs.source(path).buffered().use { it.readByteArray() } }.getOrNull()

    /** Written next to the target, then moved: a reader never sees half a file. */
    private fun write(path: Path, bytes: ByteArray) {
        val parent = path.parent ?: dir
        fs.createDirectories(parent)
        val temp = Path(parent, ".${path.name}.${kotlin.random.Random.nextLong().toULong()}.tmp")
        try {
            fs.sink(temp).buffered().use { it.write(bytes) }
            fs.atomicMove(temp, path)
        } catch (e: Exception) {
            fs.delete(temp, mustExist = false)
            throw e
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    companion object {
        const val MAX_EXTERNAL_CACHE = 64L * 1024 * 1024
    }
}

/**
 * Loads the images Markdown refers to: uploaded ones (`image:…`) from the [ImageStore], else from the server, and those
 * from the web (`https://…`) through their own client, which never sends the server's access headers.
 */
class ImageLoader(
    private val store: ImageStore,
    private val credentials: CredentialStore,
    private val apiFactory: (ServerConfig) -> NotesApi,
    external: HttpClient = HttpClient(),
) {
    private val web = external.config {
        // Redirects are followed by hand: only to https.
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) { requestTimeoutMillis = 60_000; connectTimeoutMillis = 15_000 }
    }
    // Downloads run in the loader's own scope: a caller that goes away (a card scrolled out) does not cancel
    // the download others wait for.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val running = mutableMapOf<String, Deferred<ByteArray?>>()
    private var api: Pair<ServerConfig, NotesApi>? = null

    /** The image at [url] if this device already has it (no network). */
    suspend fun cached(url: String): ByteArray? {
        ImageRef.parse(url)?.let { return store.read(it) }
        return if (url.startsWith("https://")) store.readExternal(sha256Hex(url.encodeToByteArray())) else null
    }

    /** The image at [url] (as in `![](url)`), null if there is none or it cannot be loaded now. */
    suspend fun load(url: String): ByteArray? {
        cached(url)?.let { return it }
        val download = lock.withLock {
            running.getOrPut(url) {
                scope.async {
                    try {
                        runCatching { fetch(url) }.getOrNull()
                    } finally {
                        lock.withLock { running.remove(url) }
                    }
                }
            }
        }
        return download.await()
    }

    /** One client per connection, not one per image. */
    private suspend fun api(config: ServerConfig): NotesApi = lock.withLock {
        api?.takeIf { it.first == config }?.second ?: apiFactory(config).also { api = config to it }
    }

    private suspend fun fetch(url: String): ByteArray? {
        val ref = ImageRef.parse(url)
        if (ref != null) {
            val config = credentials.load() ?: return null
            // Stored under its name only if it is what the name says.
            return api(config).image(ref)?.takeIf { sha256Hex(it) == ref.sha256 }?.also { store.put(ref, it) }
        }
        if (!url.startsWith("https://")) return null
        val key = sha256Hex(url.encodeToByteArray())
        return download(url)?.also { store.putExternal(key, it) }
    }

    private sealed interface Step {
        data class Redirect(val url: String) : Step
        class Done(val bytes: ByteArray?) : Step
    }

    private suspend fun download(start: String): ByteArray? {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            if (!url.startsWith("https://")) return null
            val from = url
            val step = web.prepareGet(from).execute { response ->
                val length = response.headers["Content-Length"]?.toLongOrNull() ?: 0
                when {
                    response.status.value in 300..399 -> response.headers["Location"]?.let { Step.Redirect(resolve(from, it)) } ?: Step.Done(null)
                    !response.status.isSuccess() || !response.headers["Content-Type"].orEmpty().startsWith("image/") -> Step.Done(null)
                    length > MAX_IMAGE_BYTES -> Step.Done(null)
                    else -> Step.Done(response.bodyAsChannel().readRemaining(MAX_IMAGE_BYTES + 1).readByteArray().takeIf { it.size <= MAX_IMAGE_BYTES })
                }
            }
            when (step) {
                is Step.Done -> return step.bytes
                is Step.Redirect -> url = step.url
            }
        }
        return null
    }

    companion object {
        private const val MAX_REDIRECTS = 5

        /** [location] of a redirect from [from], absolute or relative. */
        internal fun resolve(from: String, location: String): String = URLBuilder(from).takeFrom(location).buildString()
    }
}
