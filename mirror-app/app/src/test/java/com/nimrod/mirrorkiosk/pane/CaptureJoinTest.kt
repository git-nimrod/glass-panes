package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #33: a screen capture waits for each browser box's picture, but never forever and never finishes twice. */
class CaptureJoinTest {
    @Test fun noBoxesFinishesOnTheFirstSettle() {
        var done = 0
        val j = CaptureJoin(0) { done++ }
        j.settle(); j.settle()
        assertEquals(1, done); assertFalse(j.open)
    }

    @Test fun finishesOnlyAfterTheLastBoxIsDrawn() {
        var done = 0
        val j = CaptureJoin(2) { done++ }
        assertTrue(j.answer(1)); j.settle(); assertEquals(0, done)
        assertFalse(j.answer(1))                    // the same box twice counts once
        assertTrue(j.answer(0)); assertEquals(0, done)   // still drawing it
        j.settle(); assertEquals(1, done)
        assertFalse(j.answer(0))
        assertEquals(emptyList<Int>(), j.timeUp())
        j.settle(); assertEquals(1, done)
    }

    @Test fun timeLimitGivesTheMissingBoxesAndIgnoresLateOnes() {
        var done = 0
        val j = CaptureJoin(3) { done++ }
        j.answer(0); j.settle()
        assertEquals(listOf(1, 2), j.timeUp())
        assertEquals(0, done)                       // placeholders are drawn first
        j.settle(); assertEquals(1, done)
        assertFalse(j.answer(2)); j.settle(); assertEquals(1, done)
    }
}
