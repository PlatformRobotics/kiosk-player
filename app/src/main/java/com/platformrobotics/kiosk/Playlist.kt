package com.platformrobotics.kiosk

import java.io.File
import kotlin.random.Random

/**
 * Maps pager pages onto video files.
 *
 * The pager is given a very large number of pages laid out as repeated
 * "cycles" through the file list, and starts in the middle, so the feed wraps
 * in both directions. With shuffle on, every cycle has its own random order
 * (a reshuffle on each wrap) and a cycle never starts with the video the
 * previous cycle ended on.
 */
class Playlist(
    val generation: Int,
    val files: List<File>,
    val shuffle: Boolean,
    private val seed: Long,
    preferredPath: String?,
) {
    val size: Int = files.size
    private val cycles: Int = if (size == 0) 0 else maxOf(2, TOTAL_PAGES / size)
    val pageCount: Int = cycles * size
    val startPage: Int

    private val orderCache = HashMap<Int, IntArray>()

    init {
        startPage = if (size == 0) {
            0
        } else {
            val cycle = cycles / 2
            val want = if (preferredPath == null) -1 else files.indexOfFirst { it.path == preferredPath }
            val pos = if (want < 0) 0 else orderFor(cycle).indexOf(want).coerceAtLeast(0)
            cycle * size + pos
        }
    }

    fun fileAt(page: Int): File {
        val p = page.coerceIn(0, pageCount - 1)
        return files[orderFor(p / size)[p % size]]
    }

    fun samePathsAs(other: List<File>): Boolean {
        if (other.size != size) return false
        for (i in 0 until size) if (other[i].path != files[i].path) return false
        return true
    }

    private fun rawOrder(cycle: Int): IntArray {
        val order = IntArray(size) { it }
        // With one or two videos there is nothing to shuffle without causing a repeat.
        if (shuffle && size > 2) {
            val rnd = Random(seed * 31 + cycle)
            for (i in size - 1 downTo 1) {
                val j = rnd.nextInt(i + 1)
                val t = order[i]
                order[i] = order[j]
                order[j] = t
            }
        }
        return order
    }

    private fun orderFor(cycle: Int): IntArray {
        orderCache[cycle]?.let { return it }
        val order = rawOrder(cycle)
        if (shuffle && size > 2 && cycle > 0) {
            // The fix below only touches positions 0 and 1, so the previous
            // cycle's last entry is the same in its raw and final order.
            val prevLast = rawOrder(cycle - 1)[size - 1]
            if (order[0] == prevLast) {
                val t = order[0]
                order[0] = order[1]
                order[1] = t
            }
        }
        if (orderCache.size > 16) orderCache.clear()
        orderCache[cycle] = order
        return order
    }

    companion object {
        private const val TOTAL_PAGES = 200_000
    }
}
