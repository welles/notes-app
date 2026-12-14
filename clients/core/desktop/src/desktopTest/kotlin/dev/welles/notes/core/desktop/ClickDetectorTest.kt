package dev.welles.notes.core.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class ClickDetectorTest {
    private var time = 0L
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val events = mutableListOf<String>()

    private val detector = ClickDetector(
        intervalMillis = 400,
        onClick = { events += "click" },
        onDoubleClick = { events += "double" },
        now = { time },
        schedule = { delay, action ->
            val timer = (time + delay) to action
            timers += timer
            ({ timers.remove(timer) })
        },
    )

    private fun advance(millis: Long) {
        time += millis
        timers.filter { it.first <= time }.forEach { timers.remove(it); it.second() }
    }

    @Test
    fun singleClickRunsAfterTheInterval() {
        detector.click()
        advance(399)
        assertEquals(emptyList(), events)
        advance(1)
        assertEquals(listOf("click"), events)
    }

    @Test
    fun secondClickWithinTheIntervalIsADoubleClickOnly() {
        detector.click()
        advance(250)
        detector.click()
        advance(1000)
        assertEquals(listOf("double"), events)
    }

    @Test
    fun clicksFurtherApartAreTwoSingleClicks() {
        detector.click()
        advance(500)
        detector.click()
        advance(500)
        assertEquals(listOf("click", "click"), events)
    }

    @Test
    fun tripleClickIsOneDoubleClick() {
        detector.click()
        advance(150)
        detector.click()
        advance(150)
        detector.click()
        advance(1000)
        assertEquals(listOf("double"), events)
    }

    @Test
    fun clickAfterTheQuietTimeCountsAgain() {
        detector.click()
        advance(100)
        detector.click()
        advance(400)
        detector.click()
        advance(400)
        assertEquals(listOf("double", "click"), events)
    }
}
