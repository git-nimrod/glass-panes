package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeptReadingTest {
    private val kept = KeptReading<List<Int>, Int>(1000, 1100)
    private var taken = 0
    private fun ask(key: List<Int>, now: Long) = kept.get(key, now) { ++taken }

    @Test fun `once settled, one reading serves everyone until it is old`() {
        assertEquals(1, ask(listOf(1), 5_000))
        assertEquals(2, ask(listOf(1), 6_100))
        assertEquals(2, ask(listOf(1), 6_200))
        assertEquals(2, ask(listOf(1), 7_099))
        assertEquals(3, ask(listOf(1), 7_100))
    }

    @Test fun `after a change every reading is fresh for a while, so before and after can be compared`() {
        ask(listOf(1), 5_000); ask(listOf(1), 6_100)
        assertEquals(3, ask(listOf(1, 2), 6_200))      // a poll just after the change
        assertEquals(4, ask(listOf(1, 2), 7_299))      // the reading that counts, not the poll's
        assertEquals(4, ask(listOf(1, 2), 7_300))
    }

    @Test fun `a reading that failed is tried again`() {
        assertNull(kept.get(listOf(1), 0) { null })
        assertEquals(1, ask(listOf(1), 900))
    }
}
