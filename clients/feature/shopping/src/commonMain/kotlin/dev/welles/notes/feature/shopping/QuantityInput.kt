package dev.welles.notes.feature.shopping

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * An entry's quantity as the dialog edits it: a [number] as typed ("0,5"; empty = none) with − / +, and a free [unit]
 * (empty = pieces). Stored it stays one text ("200 ml", "2", "etwas"). Same rules as the web (`QuantityInput.cs`).
 */
@ConsistentCopyVisibility
data class QuantityInput private constructor(val number: String, val unit: String, private val stored: Stored) {
    private data class Stored(val text: String?, val number: String, val unit: String)

    private val untouched get() = number == stored.number && unit == stored.unit

    /** The number typed, valid or not; null if there is none. A point is a decimal point, never a thousands separator. */
    private val value: Double?
        get() = number.replace(',', '.').takeIf(plainNumber::matches)?.toDoubleOrNull()?.let { (it * 1000).roundToLong() / 1000.0 }

    /** No number, or one above 0 up to [MAX_NUMBER]. What was stored stays valid. */
    val valid: Boolean get() = untouched || number.isBlank() || value.let { it != null && it > 0 && it <= MAX_NUMBER }

    val canLess: Boolean get() = value.let { it != null && it > 1 }
    val canMore: Boolean get() = value.let { it == null || it < MAX_NUMBER }

    /** The next whole number; 1 without one. */
    fun more() = copy(number = format((floor(value ?: 0.0) + 1).coerceIn(1.0, MAX_NUMBER)))

    /** The previous whole number, down to 1. */
    fun less() = copy(number = format((ceil(value ?: 2.0) - 1).coerceIn(1.0, MAX_NUMBER)))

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
        private const val MAX_NUMBER = 99_999.0
        private const val NUMBER_LENGTH = 10
        private const val UNIT_LENGTH = 40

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
        private fun format(value: Double): String {
            val thousandths = (value * 1000).roundToLong()
            val decimals = (thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
            return "${thousandths / 1000}" + if (decimals.isEmpty()) "" else ",$decimals"
        }
    }
}
