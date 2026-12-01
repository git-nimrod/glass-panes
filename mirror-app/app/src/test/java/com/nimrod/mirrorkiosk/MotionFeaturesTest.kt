package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gesture research (test builds): the motion numbers made from two camera looks, and the CPU counters. */
class MotionFeaturesTest {
    private val w = 320
    private val h = 240

    /** A grey picture with a bright block whose left edge is at [x0] (picture pixels). */
    private fun picture(x0: Int, y0: Int = 20, size: Int = 60, room: Int = 80): ByteArray {
        val y = ByteArray(w * h) { room.toByte() }
        for (yy in y0 until minOf(h, y0 + size)) for (xx in x0 until minOf(w, x0 + size)) y[yy * w + xx] = 220.toByte()
        return y
    }

    @Test fun nothingMovingMeansNothingChanged() {
        val g = MotionFeatures.grid(picture(40), w, h)
        val look = MotionFeatures.compare(g, g, 10)
        assertEquals(0, look.changed)
        assertEquals(-1, look.cx)
    }

    @Test fun theWholeRoomGettingBrighterIsNotMotion() {
        val c = MotionFeatures.grid(ByteArray(w * h) { 110.toByte() }, w, h)
        val d = MotionFeatures.grid(ByteArray(w * h) { 140.toByte() }, w, h)
        assertEquals(0, MotionFeatures.compare(c, d, 10).changed)
        assertEquals(30, MotionFeatures.compare(c, d, 10).shift)
    }

    @Test fun aBlockMovingRightMovesTheCentreRight() {
        val g0 = MotionFeatures.grid(picture(20), w, h)
        val g1 = MotionFeatures.grid(picture(120), w, h)
        val g2 = MotionFeatures.grid(picture(220), w, h)
        val l1 = MotionFeatures.compare(g0, g1, 10)
        val l2 = MotionFeatures.compare(g1, g2, 10)
        assertTrue(l1.changed > 0 && l2.changed > 0)
        assertTrue("centre moves right: ${l1.cx} -> ${l2.cx}", l2.cx > l1.cx)
        assertTrue(l1.minX <= l1.maxX && l1.maxX < MotionFeatures.GW)
    }

    @Test fun movementHighUpCountsAsUpper() {
        val top = MotionFeatures.compare(MotionFeatures.grid(picture(20, y0 = 10), w, h), MotionFeatures.grid(picture(120, y0 = 10), w, h), 10)
        val low = MotionFeatures.compare(MotionFeatures.grid(picture(20, y0 = 170), w, h), MotionFeatures.grid(picture(120, y0 = 170), w, h), 10)
        assertEquals(top.changed, top.upper)
        assertEquals(0, low.upper)
        assertTrue(top.cy < 500 && low.cy > 500)
    }

    @Test fun rowsHaveElevenNumbers() {
        val look = MotionFeatures.Look(5, 100, 200, 1, 3, 2, 4, -1, 5)
        assertEquals(listOf(1234, 2, 5, 100, 200, 1, 3, 2, 4, -1, 5), look.row(1234, 2).toList())
    }

    @Test fun aTinyOrBrokenPictureGivesAnEmptyGrid() {
        assertEquals(MotionFeatures.GW * MotionFeatures.GH, MotionFeatures.grid(ByteArray(10), 320, 240).size)
        assertTrue(MotionFeatures.grid(ByteArray(10), 320, 240).all { it == 0 })
    }

    @Test fun cpuCountersParse() {
        val t = MotionFeatures.cpuTicks("cpu  100 0 50 800 50 0 0 0 0 0")!!
        assertEquals(150L, t.first)
        assertEquals(1000L, t.second)
        assertNull(MotionFeatures.cpuTicks("intr 1 2 3"))
        assertNull(MotionFeatures.cpuTicks("cpu x y z w"))
    }

    @Test fun processCountersParseEvenWithSpacesInTheName() {
        // pid (comm) state ppid pgrp session tty tpgid flags minflt cminflt majflt cmajflt utime stime ...
        val stat = "1234 (mirror kiosk) S 1 1 0 0 -1 4194560 100 0 0 0 250 75 0 0 20 0 30"
        assertEquals(325L, MotionFeatures.processTicks(stat))
        assertNull(MotionFeatures.processTicks("garbage"))
    }
}
