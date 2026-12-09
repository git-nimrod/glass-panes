package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Public issue #30: a final stays until noon the next day, or 18 h after the start if later. Same cases as the player tests. */
class GameFinalTest {
    private val zone = "America/New_York"
    private fun at(iso: String) = PaneFormat.parseIso(iso)!!

    @Test fun anAfternoonGameIsStillThereAtBreakfast() {
        val start = at("2026-12-06T15:00:00-05:00")                           // NHL at 3 pm, over by 5:30
        assertTrue(GameFinal.kept(start, at("2026-12-07T09:00:00-05:00"), zone))   // 18 h counted from the start ended at 9 am
        assertTrue(GameFinal.kept(start, at("2026-12-07T11:59:00-05:00"), zone))
        assertFalse(GameFinal.kept(start, at("2026-12-07T12:00:00-05:00"), zone))
    }

    @Test fun aLateGameKeepsItsEighteenHours() {
        val start = at("2026-12-06T20:20:00-05:00")                           // NFL at 8:20 pm
        assertTrue(GameFinal.kept(start, at("2026-12-07T14:19:00-05:00"), zone))
        assertFalse(GameFinal.kept(start, at("2026-12-07T14:21:00-05:00"), zone))
    }

    @Test fun anEarlyGameStaysAllDayThenGoesAtNoon() {
        val start = at("2026-12-06T09:30:00-05:00")                           // a morning game (Premier League)
        assertTrue(GameFinal.kept(start, at("2026-12-06T23:59:00-05:00"), zone))
        assertTrue(GameFinal.kept(start, at("2026-12-07T11:00:00-05:00"), zone))
        assertFalse(GameFinal.kept(start, at("2026-12-07T12:30:00-05:00"), zone))
        assertFalse(GameFinal.kept(start, at("2026-12-08T09:00:00-05:00"), zone))   // two days later: gone
    }

    @Test fun noonFollowsTheDisplaysZone() {
        val start = at("2026-12-06T15:00:00-05:00")
        val now = at("2026-12-07T11:30:00-05:00")                            // 16:30 UTC: past noon in London
        assertTrue(GameFinal.kept(start, now, zone))
        assertFalse(GameFinal.kept(start, now, "Europe/London"))
    }
}
