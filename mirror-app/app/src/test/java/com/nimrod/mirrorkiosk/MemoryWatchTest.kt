package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryWatchTest {
    @Test fun lowAndCriticalKeepSignalling() {
        assertTrue(MemoryWatch.shouldSignal(10))
        assertTrue(MemoryWatch.shouldSignal(15))
    }

    @Test fun backgroundLevelsSignalToo() {
        assertTrue(MemoryWatch.shouldSignal(40))
        assertTrue(MemoryWatch.shouldSignal(60))
        assertTrue(MemoryWatch.shouldSignal(80))
    }

    @Test fun nothingWhenMemoryIsFine() {
        assertFalse(MemoryWatch.shouldSignal(0))           // no trim at all
        assertFalse(MemoryWatch.shouldSignal(5))           // RUNNING_MODERATE: onTrimMemory already handles it once
        assertFalse(MemoryWatch.shouldSignal(20))          // UI_HIDDEN only means the screen is not ours
    }

    @Test fun boxesAreSkippedOnlyAfterCriticalStays() {
        var rounds = MemoryWatch.criticalRounds(0, 15)
        assertFalse(MemoryWatch.skipBoxes(rounds))          // one round of critical: a spike, boxes still open
        rounds = MemoryWatch.criticalRounds(rounds, 15)
        assertTrue(MemoryWatch.skipBoxes(rounds))           // still critical two minutes later: skip
        rounds = MemoryWatch.criticalRounds(rounds, 10)
        assertEquals(0, rounds)                             // low but no longer critical: boxes again
        assertFalse(MemoryWatch.skipBoxes(rounds))
    }

    @Test fun lowAloneNeverSkips() {
        var rounds = 0
        repeat(10) { rounds = MemoryWatch.criticalRounds(rounds, 10) }
        assertFalse(MemoryWatch.skipBoxes(rounds))
    }
}
