package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Presence in a dark room: the bar follows the picture's brightness, and the camera's dark settings do not flip back and forth. */
class PresenceDarkTest {
    @Test fun theBarFollowsTheBrightness() {
        assertEquals(10, PresenceDark.threshold(150, 10))     // a lit room: the saved threshold
        assertEquals(10, PresenceDark.threshold(84, 10))      // 12 % of 84 is 10
        assertEquals(5, PresenceDark.threshold(40, 10))
        assertEquals(3, PresenceDark.threshold(12, 10))       // never below 3 (camera noise)
        assertEquals(3, PresenceDark.threshold(0, 10))
        assertEquals(6, PresenceDark.threshold(200, 6))       // never above a lower saved threshold
        assertEquals(10, PresenceDark.threshold(-1, 10))      // no look yet
        assertEquals(2, PresenceDark.threshold(8, 10, darkRoom = true))     // on the dark-room settings the floor is 2
        assertEquals(10, PresenceDark.threshold(150, 10, darkRoom = true))
    }

    @Test fun howMuchMustChangeFollowsHowClose() {
        assertEquals(0.03, PresenceDark.shareNeeded(10, false), 1e-9)      // Normal
        assertEquals(0.03, PresenceDark.shareNeeded(18, false), 1e-9)      // Near
        assertEquals(0.015, PresenceDark.shareNeeded(6, false), 1e-9)      // Across the room
        assertEquals(0.01, PresenceDark.shareNeeded(3, false), 1e-9)       // Anything
        assertEquals(0.015, PresenceDark.shareNeeded(10, true), 1e-9)      // a dark room: at most 1.5 %
        assertEquals(0.01, PresenceDark.shareNeeded(3, true), 1e-9)
    }

    @Test fun aLoweredBarNeedsTwoLooksInARow() {
        assertEquals(1, PresenceDark.looksNeeded(10, 10))
        assertEquals(2, PresenceDark.looksNeeded(4, 10))
    }

    @Test fun theMeanIsTheAverageSquare() {
        assertEquals(15, PresenceDark.mean(intArrayOf(10, 20, 10, 20)))
        assertEquals(-1, PresenceDark.mean(IntArray(0)))
    }

    @Test fun theDarkRecordingCountsAtEachThreshold() {
        // a dark room (8) where four squares rise by 3, 5 and 12 levels, and the whole room drifts by +1
        val prev = IntArray(192) { 8 }
        val cur = IntArray(192) { 9 }
        cur[0] = 8 + 1 + 3; cur[1] = 8 + 1 + 5; cur[2] = 8 + 1 + 12; cur[3] = 8 + 1 + 12
        // over 2: all four; over 3: the 5 and the 12s; over 4: the same; over 6: the 12s; over 10: the 12s
        assertEquals(listOf(4, 3, 3, 2, 2), DarkProbe.counts(prev, cur).toList())
        assertEquals(listOf(0, 0, 0, 0, 0), DarkProbe.counts(IntArray(3), IntArray(4)).toList())     // mismatched grids count nothing
    }

    @Test fun darkModeWaitsAndKeepsAGap() {
        val m = PresenceDark.Mode()
        assertFalse(m.update(20, 0))                          // dark, but not for long enough yet
        assertFalse(m.update(20, 9_000))
        assertTrue(m.update(20, 10_000)); assertTrue(m.dark)
        // longer exposures make it brighter, but not "lit": no flip back
        assertFalse(m.update(60, 11_000)); assertFalse(m.update(60, 30_000)); assertTrue(m.dark)
        // a lamp comes on: lit again after 10 s of it
        assertFalse(m.update(150, 31_000))
        assertFalse(m.update(150, 40_000))
        assertTrue(m.update(150, 41_000)); assertFalse(m.dark)
        // a moment of dark (someone walks between the lamp and the camera) does not count
        assertFalse(m.update(10, 50_000)); assertFalse(m.update(100, 52_000)); assertFalse(m.update(10, 61_000)); assertFalse(m.dark)
    }
}
