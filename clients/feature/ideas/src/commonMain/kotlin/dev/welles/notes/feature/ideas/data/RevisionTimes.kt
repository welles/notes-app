package dev.welles.notes.feature.ideas.data

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** When a version was written, on this device's clock: "14:39", "Gestern 14:39", "03.12. 14:39", "03.12.2025 14:39". */
class RevisionTimes(private val clock: Clock = Clock.System, private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() }) {
    fun label(iso: String): String {
        val at = runCatching { Instant.parse(iso) }.getOrNull() ?: return ""
        val local = at.toLocalDateTime(zone())
        val today = clock.now().toLocalDateTime(zone()).date
        val time = "${two(local.hour)}:${two(local.minute)}"
        val days = today.toEpochDays() - local.date.toEpochDays()
        return when {
            days == 0L -> time
            days == 1L -> "Gestern $time"
            local.year == today.year -> "${two(local.day)}.${two(local.month.ordinal + 1)}. $time"
            else -> "${two(local.day)}.${two(local.month.ordinal + 1)}.${local.year} $time"
        }
    }

    private fun two(n: Int) = n.toString().padStart(2, '0')
}
