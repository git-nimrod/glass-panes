package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameWatchTest {
    @Test fun smoothAndStallingFramesAreCounted() {
        val s = FrameWatch.Stats()
        var t = 0L
        repeat(61) { s.add(t); t += 16_666_667L }            // a smooth second
        assertEquals(60, s.fps); assertEquals(0, s.slowPct)
        t += 200_000_000L; s.add(t)                           // one 216 ms stall
        assertEquals(1, s.slow); assertEquals(216L, s.worstMs)
        assertEquals("50 fps, 2% slow frames, worst stall 216 ms", s.summary())
    }
}
