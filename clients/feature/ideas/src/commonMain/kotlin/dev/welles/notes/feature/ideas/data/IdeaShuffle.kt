package dev.welles.notes.feature.ideas.data

import kotlin.random.Random

/**
 * A random order that stays the same for the same [seed] (the widget "Ideenliste": one per day), so redrawing after a
 * sync does not move the list under the finger. Each idea has its own place: one added or gone leaves the others' order.
 */
fun List<Idea>.shuffledBy(seed: String): List<Idea> =
    map { it to Random("$seed/${it.id}".hashCode()).nextLong() }
        .sortedWith(compareBy({ it.second }, { it.first.id }))
        .map { it.first }
