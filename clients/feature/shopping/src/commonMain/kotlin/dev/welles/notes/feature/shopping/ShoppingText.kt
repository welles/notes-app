package dev.welles.notes.feature.shopping

import kotlin.uuid.Uuid

/** The fixed category set, in the order one walks through a typical supermarket (same as the server). */
object ShoppingCategories {
    val all: List<Pair<String, String>> = listOf(
        "produce" to "Obst & Gemüse",
        "bakery" to "Brot & Backwaren",
        "dairy" to "Kühlregal",
        "meat" to "Fleisch, Wurst & Fisch",
        "frozen" to "Tiefkühl",
        "pantry" to "Nudeln, Reis & Konserven",
        "baking" to "Backen & Gewürze",
        "breakfast" to "Frühstück",
        "sweets" to "Süßes & Snacks",
        "drinks" to "Getränke",
        "drugstore" to "Drogerie",
        "household" to "Haushalt",
    )

    /** Deliberately no category: shown like none, never filled in by the server. */
    const val NONE = "none"

    /** Known key or null: unknown keys (newer versions) are shown as no category but kept in the data. */
    fun known(key: String?): String? = key?.takeIf { k -> all.any { it.first == k } }

    fun label(key: String): String = all.firstOrNull { it.first == key }?.second ?: key

    /** Sort index; no category comes first. */
    fun order(key: String?): Int = known(key)?.let { k -> all.indexOfFirst { it.first == k } + 1 } ?: 0
}

/** Text rules shared with the server (`ShoppingText.cs`): the same results on every platform. */
object ShoppingText {
    /** Namespace of the product ids (UUIDv5). */
    val productNamespace: Uuid = Uuid.parse("7566c10e-064b-4eff-a3a0-2ba5474a3cd6")

    // .NET's \s: Unicode white space including no-break spaces (the JVM's \s is ASCII only).
    private val whitespace = Regex("[\\s\\p{Z}\\u0085]+")

    /** NFC, trimmed, inner whitespace collapsed to one space, lower case (invariant). */
    fun normalize(name: String): String = whitespace.replace(nfc(name).trim(), " ").lowercase()

    /** "Milch" and " milch " are the same product on every device. */
    fun productId(name: String): String {
        val hash = sha1(productNamespace.toByteArray() + normalize(name).encodeToByteArray())
        hash[6] = ((hash[6].toInt() and 0x0F) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3F) or 0x80).toByte()
        return Uuid.fromByteArray(hash.copyOf(16)).toString()
    }

    /** Trimmed, inner whitespace collapsed (how names are stored). */
    fun clean(input: String): String = whitespace.replace(input.trim(), " ")

    // "El" is a name ("2 El Tony Mate"), EL a spoon.
    private val quantityPrefix = Regex(
        "^(?<q>\\d+(?:[.,]\\d+)?\\s?(?:x|×|g|kg|mg|ml|cl|l|liter|stk\\.?|stück|pck\\.?|pkg\\.?|packungen|packung|pack|dosen|dose|flaschen|flasche|becher|bund|gläser|glas|beutel|tüten|tüte|kisten|kiste|netz|rollen|rolle|(?-i:EL|el|TL|tl)|dl|prisen|prise|zehen|zehe|scheiben|scheibe|stangen|stange|würfel|tassen|tasse)?)\\s(?<n>\\S.*)$",
        RegexOption.IGNORE_CASE,
    )

    /** "2 Milch" → ("2", "Milch"), "500 g Hack" → ("500 g", "Hack"); otherwise no quantity. */
    fun split(input: String): Pair<String?, String> {
        val text = clean(input)
        val m = quantityPrefix.find(text) ?: return null to text
        return m.groups["q"]!!.value to m.groups["n"]!!.value
    }
}

internal expect fun nfc(text: String): String

internal expect fun sha1(bytes: ByteArray): ByteArray
