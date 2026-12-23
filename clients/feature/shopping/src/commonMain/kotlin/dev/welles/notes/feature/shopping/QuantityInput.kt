package dev.welles.notes.feature.shopping

/**
 * An entry's quantity as the dialog edits it: a [number] as typed ("0,5"; empty = none) with − / +, and a free [unit]
 * (empty = pieces). Stored it stays one text ("200 ml", "2", "etwas"). Same rules as the web (`QuantityInput.cs`).
 */
@ConsistentCopyVisibility
data class QuantityInput private constructor(val number: String, val unit: String, private val stored: Stored) {
    private data class Stored(val text: String?, val number: String, val unit: String)

    private val untouched get() = number == stored.number && unit == stored.unit

    /**
     * The number typed in thousandths, valid or not; null if there is none. A point is a decimal point ("0.5") except in
     * "1.500": that is 1500 in German.
     */
    private val value: Long?
        get() {
            val plain = if (thousands.matches(number)) number.replace(".", "") else number.replace(',', '.')
            if (!plainNumber.matches(plain)) return null
            val decimals = plain.substringAfter('.', "").padEnd(4, '0')
            val whole = plain.substringBefore('.').ifEmpty { "0" }.let { it.toLongOrNull() ?: Long.MAX_VALUE }
                .coerceAtMost(Int.MAX_VALUE.toLong()) // far too large either way, and no overflow
            return whole * 1000 + decimals.take(3).toInt() + if (decimals[3] >= '5') 1 else 0
        }

    /** No number, or one above 0 up to [MAX_NUMBER]. What was stored stays valid. */
    val valid: Boolean get() = untouched || number.isBlank() || value.let { it != null && it > 0 && it <= MAX_NUMBER * 1000 }

    val canLess: Boolean get() = value.let { it != null && it > 1000 }

    /** Not for an amount that is all unit ("1/2 Bund", "2-3"): a 1 in front would change what it says. */
    val canMore: Boolean
        get() = value.let { if (it != null) it < MAX_NUMBER * 1000 else !(number.isBlank() && unit.trimStart().firstOrNull().let { c -> c != null && c in '0'..'9' }) }

    /** The next whole number; 1 without one. */
    fun more() = copy(number = ((value ?: 0) / 1000 + 1).coerceIn(1, MAX_NUMBER).toString())

    /** The previous whole number, down to 1. */
    fun less() = copy(number = (((value ?: 2000) + 999) / 1000 - 1).coerceIn(1, MAX_NUMBER).toString())

    /** Digits and one decimal separator. */
    fun withNumber(text: String): QuantityInput {
        val typed = StringBuilder()
        for (c in text) if (c in '0'..'9' || ((c == ',' || c == '.') && ',' !in typed && '.' !in typed)) typed.append(c)
        return copy(number = typed.take(NUMBER_LENGTH).toString())
    }

    fun withUnit(text: String) = copy(unit = text.take(UNIT_LENGTH))

    /** The text to store, null for none. Left alone, it is exactly what was stored ("500g"). */
    val text: String?
        get() = if (untouched) stored.text else ShoppingText.clean("${value?.let(::format).orEmpty()} $unit").ifEmpty { null }

    companion object {
        private const val MAX_NUMBER = 99_999L
        private const val NUMBER_LENGTH = 10
        private const val UNIT_LENGTH = 40

        private val thousands = Regex("[1-9][0-9]{0,2}\\.[0-9]{3}")
        private val plainNumber = Regex("[0-9]+\\.?[0-9]*|\\.[0-9]+")

        // A unit may start with a digit ("2 500 g Packung"), but "1 1/2" is no number with a unit.
        private val parts = Regex("^([0-9]+(?:[.,][0-9]+)?)\\s*((?:(?<=\\s)[0-9](?![0-9]*/)|[\\p{L}×(]).*)?$")

        /** Text that does not start with a plain number ("etwas", "1/2 Bund", "2-3") is all unit. */
        fun of(stored: String?): QuantityInput {
            val text = ShoppingText.clean(stored.orEmpty())
            val match = parts.find(text)
            val number = match?.groupValues?.get(1).orEmpty()
            val unit = if (match != null) match.groupValues[2] else text
            return QuantityInput(number, unit, Stored(stored, number, unit))
        }

        /** Up to three decimals without trailing zeros, with a comma: "0,5", "10". */
        private fun format(thousandths: Long): String {
            val decimals = (thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
            return "${thousandths / 1000}" + if (decimals.isEmpty()) "" else ",$decimals"
        }
    }
}
