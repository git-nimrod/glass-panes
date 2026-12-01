package com.nimrod.mirrorkiosk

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
}
