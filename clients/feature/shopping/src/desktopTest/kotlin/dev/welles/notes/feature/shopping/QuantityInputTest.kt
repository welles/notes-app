package dev.welles.notes.feature.shopping

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The same cases as on the server (`QuantityInputTests`). */
class QuantityInputTest {
    @Test
    fun a_stored_quantity_is_split_and_kept_if_left_alone() {
        for ((stored, number, unit) in listOf(
            Triple(null, "", ""),
            Triple("2", "2", ""),
            Triple("200ml", "200", "ml"),
            Triple("1,5 l", "1,5", "l"),
            Triple("2x", "2", "x"),
            Triple("etwas", "", "etwas"),
            Triple("1/2 Bund", "", "1/2 Bund"),
            Triple("1 1/2 Tassen", "", "1 1/2 Tassen"),
            Triple("2-3", "", "2-3"),
            Triple("2 500 g Packung", "2", "500 g Packung"),
        )) {
            val input = QuantityInput.of(stored)
            assertEquals(number to unit, input.number to input.unit, stored)
            assertEquals(stored, input.text)
            assertTrue(input.valid, stored)
        }
    }

    @Test
    fun number_and_unit_become_one_text() {
        for ((number, unit, text) in listOf(
            Triple("200", "ml", "200 ml"),
            Triple("0.5", "l", "0,5 l"),
            Triple("1.500", "g", "1500 g"),
            Triple("0.125", "l", "0,125 l"),
            Triple("1,0005", "l", "1,001 l"),
            Triple("3", "", "3"),
            Triple("", "", null),
            Triple("", "etwas", "etwas"),
            Triple("2", "  große  Dosen ", "2 große Dosen"),
        )) {
            val input = QuantityInput.of("7 kg").withNumber(number).withUnit(unit)
            assertTrue(input.valid)
            assertEquals(text, input.text)
        }
    }

    @Test
    fun plus_and_minus_step_to_whole_numbers_and_keep_the_unit() {
        for ((stored, more, less) in listOf(
            Triple(null, "1", null),
            Triple("1", "2", null),
            Triple("200 ml", "201 ml", "199 ml"),
            Triple("1,5 l", "2 l", "1 l"),
            Triple("1.000 g", "1001 g", "999 g"),
            Triple("etwas", "1 etwas", null),
        )) {
            val input = QuantityInput.of(stored)
            assertEquals(more, input.more().text)
            assertEquals(less != null, input.canLess, stored)
            if (less != null) assertEquals(less, input.less().text)
        }
    }

    @Test
    fun an_amount_that_is_all_unit_has_no_steps() {
        for (stored in listOf("1/2 Bund", "2-3")) {
            assertFalse(QuantityInput.of(stored).canMore, stored)
            assertFalse(QuantityInput.of(stored).canLess, stored)
        }
        assertTrue(QuantityInput.of("etwas").canMore)
    }

    @Test
    fun other_numbers_are_invalid_and_letters_are_not_typed() {
        for (number in listOf("0", "100000", ",")) assertFalse(QuantityInput.of(null).withNumber(number).valid, number)
        val huge = QuantityInput.of(null).withNumber("9999999999")
        assertFalse(huge.valid || huge.canMore)
        assertEquals("1,55", QuantityInput.of(null).withNumber("1,5.5 kg").number)
    }
}
