package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneReadsTest {
    @Test fun `only what the pane looked at, and the display's own entities, redraw it`() {
        val r = PaneReads()
        r.note("weather.home"); r.note("weather.home")
        assertTrue(r.touches(listOf("light.a", "weather.home"), "select.m", null))
        assertTrue(r.touches(listOf("select.m"), "select.m", null))
        assertFalse(r.touches(listOf("light.a", "light.b"), "select.m", null))
        assertFalse(r.touches(emptyList(), "select.m"))
    }

    @Test fun `another pane starts with nothing looked at`() {
        val r = PaneReads()
        r.note("light.a"); r.clear(); r.note("light.b")
        assertFalse(r.touches(listOf("light.a")))
        assertTrue(r.touches(listOf("light.b")))
    }
}
