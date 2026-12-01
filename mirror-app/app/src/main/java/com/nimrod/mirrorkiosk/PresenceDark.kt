package com.nimrod.mirrorkiosk

import kotlin.math.max
import kotlin.math.min

/**
 * Presence in a dark room. Pure, so it is unit-tested.
 *
 * Presence calls it motion when squares of a tiny brightness grid change by more than a threshold (10 of 255 by default). In a
 * dark room the whole picture is only about 10 to 30 levels bright, so someone walking in changes a square by just a few levels
 * and never clears it. So:
 * - [threshold]: the bar follows the picture's brightness (12 % of it, at least 3, or 2 on the dark-room camera settings: an empty
 *   dark room recorded on the tested mirror changed by exactly 0 for minutes, while a person changed 10-80 squares), never above
 *   the saved threshold;
 * - [shareNeeded]: how much of the picture must change follows the "How close" setting (its saved threshold), and is at most
 *   1.5 % in a dark room, so someone further away (fewer squares) is still noticed;
 * - [looksNeeded]: with the bar lowered, two changed looks in a row are needed, because a dark picture is noisy;
 * - [Mode]: after a while of a dark picture the camera is asked for longer exposures (Presence), and back when it is lit again.
 *   The two levels are far apart, because longer exposures make the dark picture brighter.
 */
object PresenceDark {
    /** The average brightness of a grid, 0 to 255 (-1 for an empty one). */
    fun mean(grid: IntArray): Int = if (grid.isEmpty()) -1 else (grid.sumOf { it.toLong() } / grid.size).toInt()

    /** The change a square must make to count, for a picture this bright: the saved threshold in a lit room, lower in a dark one. */
    fun threshold(mean: Int, saved: Int, darkRoom: Boolean = false): Int =
        if (mean < 0) saved else min(saved, max(if (darkRoom) 2 else 3, Math.round(mean * 0.12f)))

    /** The share of the picture's squares that must change for a look to count: 3 % normally, 1.5 % with "Across the room" (a saved
     *  threshold of 6 or less), 1 % with "Anything" (3 or less); at most 1.5 % in a dark room. */
    fun shareNeeded(saved: Int, darkRoom: Boolean): Double {
        val base = if (saved <= 3) 0.01 else if (saved <= 6) 0.015 else 0.03
        return if (darkRoom) min(base, 0.015) else base
    }

    /** How many changed looks in a row count as someone there: 1, or 2 when the bar was lowered for a dark picture. */
    fun looksNeeded(thr: Int, saved: Int): Int = if (thr < saved) 2 else 1

    /** Dark or not, with a gap and a delay so it does not flip back and forth: dark after [holdMs] below [darkBelow], lit again after
     *  [holdMs] above [lightAbove]. */
    class Mode(val darkBelow: Int = 35, val lightAbove: Int = 110, val holdMs: Long = 10_000) {
        var dark = false; private set
        private var since = -1L

        /** Feed one look's brightness; true when it flipped. */
        fun update(mean: Int, ms: Long): Boolean {
            if (mean < 0) { since = -1; return false }
            val other = if (dark) mean > lightAbove else mean < darkBelow
            if (!other) { since = -1; return false }
            if (since < 0) since = ms
            if (ms - since < holdMs) return false
            dark = !dark; since = -1
            return true
        }
    }
}
