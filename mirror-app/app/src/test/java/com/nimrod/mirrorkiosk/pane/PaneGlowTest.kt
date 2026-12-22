package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The glows on the House pane had flat sides: they were drawn in views exactly as big as what glows. */
class PaneGlowTest {
    @Test fun aGlowGetsRoomForAllOfIt() {
        // the lights' dots (7), a person at home (8), a 151 px ring (3 of its 100 units)
        for (r in listOf(7f, 8f, 3 * 1.51f)) assertTrue("$r", PaneGlow.room(r) >= r * 1.7f)
        assertEquals(0, PaneGlow.room(0f))
    }

    @Test fun theHaloIsBiggerThanTheCover() = assertEquals(1.5f, PaneGlow.HALO, 0.001f)
}
