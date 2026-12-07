package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test

/** Public issue #26: a break in a live game shows the break, not the period number. Same cases as the player's sports tests. */
class GamePeriodTest {
    @Test fun aBreakWinsOverThePeriodNumber() {
        assertEquals("End of 2nd", GamePeriod.text(2.0, "End of 2nd"))           // NHL second intermission: Team Tracker keeps quarter 2
        assertEquals("Halftime", GamePeriod.text(2.0, "Halftime"))               // NFL / NBA
        assertEquals("End of 1st", GamePeriod.text("1", "End of 1st"))
        assertEquals("2nd Intermission", GamePeriod.text(2.0, "2nd Intermission"))
    }

    @Test fun playRunningShowsThePeriod() {
        assertEquals("2nd", GamePeriod.text(2.0, "12:41 - 2nd"))                 // never the running clock
        assertEquals("3rd", GamePeriod.text(3.0, ""))
        assertEquals("Top 5th", GamePeriod.text(null, "Top 5th"))                // no period number: read out of the clock
        assertEquals("", GamePeriod.text(null, null))
    }
}
