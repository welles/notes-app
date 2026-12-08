package dev.welles.notes.core.model

/**
 * An uploaded image as Markdown refers to it: `image:<sha256>.<ext>` – the same as the server's `Notes.Core/Web/ImageRef.cs`.
 * The name is the SHA-256 of the file (lowercase hex), so an image never changes and the same picture is stored once.
 */
data class ImageRef(val sha256: String, val extension: String) {
    /** File name, e.g. `ab12….webp`. */
    val fileName: String get() = "$sha256.$extension"

    /** Where the server serves it. */
    val path: String get() = "/api/images/$fileName"

    val contentType: String get() = CONTENT_TYPES.getValue(extension)

    override fun toString(): String = SCHEME + fileName

    companion object {
        const val SCHEME = "image:"

        /** File types and their content types; everything else is refused. */
        val CONTENT_TYPES = mapOf("webp" to "image/webp", "jpg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif")

        private val name = Regex("^([0-9a-f]{64})\\.(webp|jpg|png|gif)$")

        fun parse(url: String): ImageRef? = if (url.startsWith(SCHEME)) parseFileName(url.substring(SCHEME.length)) else null

        fun parseFileName(fileName: String): ImageRef? =
            name.matchEntire(fileName)?.let { ImageRef(it.groupValues[1], it.groupValues[2]) }
    }
}
