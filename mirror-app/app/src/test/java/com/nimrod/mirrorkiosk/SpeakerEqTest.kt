package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The speakers' curve is only used on the bands it was made for. */
class SpeakerEqTest {
    @Test fun onlyOnItsOwnBands() {
        assertTrue(SpeakerEq.fits(listOf(60, 230, 910, 3600, 14000)))
        assertFalse(SpeakerEq.fits(listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)))
        assertFalse(SpeakerEq.fits(emptyList()))
    }

    @Test fun oneGainForEachBand() = assertEquals(5, SpeakerEq.DB.size)
}
