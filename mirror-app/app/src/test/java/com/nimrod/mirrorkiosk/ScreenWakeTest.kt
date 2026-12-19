package com.nimrod.mirrorkiosk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Public #63: the screen lit again 10-100 ms after the Screen switch turned it off. Such a wake is noted in the diary. */
class ScreenWakeTest {
    @Test fun aWakeRightAfterAnOffIsTheScreenComingStraightBack() {
        assertTrue(ScreenWake.cameBackEarly(offAskedMs = 50_000L, sinceOffMs = 80L))
        assertTrue(ScreenWake.cameBackEarly(offAskedMs = 50_000L, sinceOffMs = ScreenWake.EARLY_MS))
    }

    @Test fun aLaterWakeIsSomeoneWakingIt() {
        assertFalse(ScreenWake.cameBackEarly(offAskedMs = 50_000L, sinceOffMs = ScreenWake.EARLY_MS + 1))
    }

    @Test fun noOffAskedMeansNothingToReport() {
        assertFalse(ScreenWake.cameBackEarly(offAskedMs = 0L, sinceOffMs = 10L))
    }
}
