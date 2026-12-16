package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screen follows presence: when the screen dims, and to what. Same rules as the Linux kiosk (agent.py light_now). */
class PresenceLightTest {
    @Test fun dimsOnlyWhenFollowingAWorkingCameraThatSeesNobody() {
        assertTrue(PresenceLight.dimmed(follows = true, presenceOn = true, cameraState = "running", someone = false))
        assertFalse("switch off", PresenceLight.dimmed(false, true, "running", false))
        assertFalse("presence off", PresenceLight.dimmed(true, false, "running", false))
        assertFalse("someone there", PresenceLight.dimmed(true, true, "running", true))
        assertFalse("not decided yet", PresenceLight.dimmed(true, true, "running", null))
        for (broken in listOf("off", "starting", "no camera", "stalled", "camera error 100", "error: busy"))
            assertFalse("a $broken camera never darkens the screen", PresenceLight.dimmed(true, true, broken, false))
    }

    @Test fun shownLevelIsTheAskedLevelOrTheAwayLevelButNeverBrighter() {
        assertEquals(80, PresenceLight.shown(asked = 80, away = 0, dimmed = false))
        assertEquals(-1, PresenceLight.shown(-1, 0, false))             // Android's own level stays Android's own
        assertEquals(0, PresenceLight.shown(80, 0, true))
        assertEquals(20, PresenceLight.shown(80, 20, true))
        assertEquals(10, PresenceLight.shown(10, 50, true))              // dimming never makes the screen brighter
        assertEquals(30, PresenceLight.shown(-1, 30, true))
        assertEquals(100, PresenceLight.shown(100, 250, true))           // a bad away level is held to 0-100
    }

    @Test fun theWalkUpRiseLooksEvenAndEndsAtTheTarget() {
        assertEquals(5f, PresenceLight.rise(5f, 70f, 0, 1000), 0.001f)
        assertEquals(70f, PresenceLight.rise(5f, 70f, 1000, 1000), 0.001f)
        assertEquals(70f, PresenceLight.rise(5f, 70f, 5000, 1000), 0.001f)
        assertEquals("no fade = at once", 70f, PresenceLight.rise(5f, 70f, 10, 0), 0.001f)
        val half = PresenceLight.rise(0f, 100f, 500, 1000)
        assertEquals("half way to the eye is an eighth of the light, the same curve as the Linux kiosk", 12.5f, half, 0.01f)
        assertTrue("no snap on: a fifth of the way in it is still dim", PresenceLight.rise(0f, 100f, 200, 1000) < 3f)
    }

    @Test fun fromADarkScreenTheLightSnapsOnAndThePaneFades() {
        assertTrue(PresenceLight.snaps(true, 1000, 0f, 70f))
        assertFalse("from a lit away level the light still rises", PresenceLight.snaps(true, 1000, 5f, 70f))
        assertFalse("no fade: nothing to do", PresenceLight.snaps(true, 0, 0f, 70f))
        assertFalse("only a walk-up", PresenceLight.snaps(false, 1000, 0f, 70f))
        assertFalse("Android's own level is not dark", PresenceLight.snaps(true, 1000, -1f, 70f))
        assertEquals("{\"ok\":true,\"dark\":true,\"fade_ms\":1500,\"lit\":2}", PresenceLight.lightJson(true, 1500, 2))
        assertEquals(25_000L, PresenceLight.waitMs("60"))
        assertEquals(1_500L, PresenceLight.waitMs("1.5"))
        assertEquals(0L, PresenceLight.waitMs(null))
        assertEquals(0L, PresenceLight.waitMs("x"))
        assertEquals(0L, PresenceLight.waitMs("-3"))
    }

    @Test fun brightnessNowIsZeroWhileTheScreenIsOff() {
        assertEquals(0, PresenceLight.now(screenOn = false, shown = 80))
        assertEquals(80, PresenceLight.now(true, 80))
        assertEquals(-1, PresenceLight.now(true, -1))
    }
}
