package com.pocaille.mediaplayer.background

import kotlin.random.Random

/**
 * Order of a background playlist (PLAN.md 4.4): followed in order, or shuffled without immediate repetition
 * (a full shuffled round, then another one whose first item is not the last one played).
 * An item that failed (shader that does not compile, missing file) is skipped from then on: one try only.
 * Pure logic, no Android: unit tested.
 */
class Playlist(val items: List<String>, val shuffle: Boolean, private val random: Random = Random.Default) {

    private val failed = mutableSetOf<String>()
    private var index = -1                         // order mode: index of the current item
    private val bag = ArrayDeque<Int>()            // shuffle mode: indices left in this round
    private val history = ArrayDeque<Int>()        // indices played, newest last (previous())

    var current: String? = null
        private set

    val isEmpty get() = items.isEmpty()
    val playable get() = items.filter { it !in failed }

    fun isFailed(name: String) = name in failed

    fun markFailed(name: String) { failed += name }

    /** Every item gets one more try (reload of the shaders). */
    fun clearFailed() { failed.clear() }

    /** Next item to show, or null if nothing is playable. */
    fun next(): String? {
        val i = if (shuffle) nextShuffled() else step(+1)
        return go(i, record = true)
    }

    /** Item shown before the current one (order mode: the one before in the list), or null. */
    fun previous(): String? {
        if (!shuffle) return go(step(-1), record = true)
        // shuffle: walk back the history, skipping failed items
        if (history.isNotEmpty()) history.removeLast()
        while (history.isNotEmpty()) {
            val i = history.last()
            if (items[i] !in failed) return go(i, record = false)
            history.removeLast()
        }
        return go(nextShuffled(), record = true)
    }

    private fun go(i: Int, record: Boolean): String? {
        if (i < 0) { current = null; return null }
        index = i
        current = items[i]
        if (record) {
            history.addLast(i)
            while (history.size > MAX_HISTORY) history.removeFirst()
        }
        return current
    }

    private fun step(dir: Int): Int {
        val n = items.size
        if (n == 0) return -1
        var i = if (index < 0) (if (dir > 0) -1 else 0) else index
        repeat(n) {
            i = ((i + dir) % n + n) % n
            if (items[i] !in failed) return i
        }
        return -1
    }

    private fun nextShuffled(): Int {
        if (playable.isEmpty()) return -1
        while (true) {
            if (bag.isEmpty()) refill()
            val i = bag.removeFirst()
            if (items[i] !in failed) return i
        }
    }

    private fun refill() {
        val order = items.indices.filter { items[it] !in failed }.shuffled(random).toMutableList()
        // no immediate repetition across rounds (by name: the same file may be listed twice)
        if (order.size > 1 && items[order[0]] == current) {
            val j = order.indexOfFirst { items[it] != current }
            if (j > 0) { val t = order[0]; order[0] = order[j]; order[j] = t }
        }
        bag.addAll(order)
    }

    companion object { const val MAX_HISTORY = 50 }
}
