package dev.welles.notes.feature.checklists.data

import kotlin.uuid.Uuid

/**
 * The key of the icon of a section's or point's text (`checklists.icon`), the same on every platform as on the server
 * (`ChecklistText.cs`); shared cases: `api/checklist-icon-ids.json`.
 */
object ChecklistText {
    val iconNamespace: Uuid = Uuid.parse("774fa3bc-2fb2-4fa3-a49e-85905deaa772")

    /** Exactly the server's white space (.NET's `\s`), spelled out: the JVM's `\s` is ASCII only. */
    private val whitespace = Regex("[\\t\\n\\u000B\\f\\r \\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")

    /** All leading counts ("3×", "3 x", "3X ", also several), the last one followed by a non-space. */
    private val counts = Regex("^(?:[0-9]+ ?(?:× ?|[xX] ))+(?=[^ ])")

    /** The text as drawn and stored for its icon: "3× T-Shirt" → "T-Shirt". */
    fun bare(text: String): String {
        val clean = whitespace.replace(nfc(text), " ").trim(' ')
        val bare = counts.replace(clean, "")
        return bare.ifEmpty { clean }
    }

    /** Lower case per character with the simple mapping; a character whose lower case would be longer stays (İ). */
    fun normalize(text: String): String = buildString {
        for (c in bare(text)) {
            val lower = c.lowercase()
            append(if (lower.length == 1) lower else c.toString())
        }
    }

    /** Id of the `checklists.icon` of a title (UUIDv5). */
    fun iconId(text: String): String {
        val hash = sha1(iconNamespace.toByteArray() + normalize(text).encodeToByteArray())
        hash[6] = ((hash[6].toInt() and 0x0F) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3F) or 0x80).toByte()
        return Uuid.fromByteArray(hash.copyOf(16)).toString()
    }
}

internal expect fun nfc(text: String): String

internal expect fun sha1(bytes: ByteArray): ByteArray
