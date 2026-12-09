package com.nimrod.mirrorkiosk.pane

/**
 * Waits for the pictures of [count] browser boxes during a screen capture (issue #33), then calls [finished] exactly once: when every
 * box has answered, or at the time limit, whichever comes first. A box that answers after the limit is ignored. No Android in here,
 * so CaptureJoinTest runs it on a PC. Main thread only.
 *
 * Per box: `if (answer(i)) draw it`, then `settle()`. At the time limit: draw a placeholder for each of `timeUp()`, then `settle()`.
 */
class CaptureJoin(count: Int, private val finished: () -> Unit) {
    private val answered = BooleanArray(count)
    private var left = count
    var open = true; private set

    /** Box [i] answered. True when its picture (or placeholder) should still be drawn. */
    fun answer(i: Int): Boolean {
        if (!open || i !in answered.indices || answered[i]) return false
        answered[i] = true
        left--
        return true
    }

    /** The time limit: the boxes that never answered (draw placeholders for them, then settle). Empty once finished. */
    fun timeUp(): List<Int> {
        if (!open) return emptyList()
        val late = answered.indices.filter { !answered[it] }
        late.forEach { answered[it] = true }
        left = 0
        return late
    }

    /** Call after drawing: finishes once nothing is left. */
    fun settle() { if (open && left <= 0) { open = false; finished() } }
}
