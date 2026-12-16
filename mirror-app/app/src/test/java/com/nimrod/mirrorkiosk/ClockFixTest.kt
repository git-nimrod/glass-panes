package com.nimrod.mirrorkiosk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockFixTest {
    private val ha = 1_797_446_778_000L       // Dec 16, 2026

    @Test fun aClockStuckIn1970IsSetFromHomeAssistant() {
        assertTrue(ClockFix.shouldSet(997_264L, ha))
    }

    @Test fun aSmallDriftIsLeftToAndroid() {
        assertFalse(ClockFix.shouldSet(ha + 59_000, ha))
        assertTrue(ClockFix.shouldSet(ha + 61_000, ha))
    }

    @Test fun anUnbelievableHomeAssistantTimeIsNeverUsed() {
        assertFalse(ClockFix.shouldSet(997_264L, 0L))           // no Date header
        assertFalse(ClockFix.shouldSet(997_264L, 1_000_000L))
    }

    @Test fun aWrongClockIsLookedAtEveryRoundASaneOneEverySixHours() {
        assertTrue(ClockFix.due(997_264L, 100_000, 90_000))
        assertTrue(ClockFix.due(ha, 100_000, 0))
        assertFalse(ClockFix.due(ha, 100_000, 90_000))
        assertTrue(ClockFix.due(ha, 90_000 + ClockFix.EVERY_MS, 90_000))
    }
}
