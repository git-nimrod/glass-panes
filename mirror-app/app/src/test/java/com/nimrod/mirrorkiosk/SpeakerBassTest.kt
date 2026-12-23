package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which devices get the speaker's bass, and the Android volume step it starts at. */
class SpeakerBassTest {
    @Test fun onlyAGen1OnAndroid6() {
        assertTrue(SpeakerBass.fits(23, "msm8916", false))
        assertTrue(SpeakerBass.fits(23, "MSM8916", false))
        assertFalse("a Mirror 1.1", SpeakerBass.fits(29, "msm8916", true))
        assertFalse("a newer Android, where headphones may be a real socket", SpeakerBass.fits(28, "msm8916", false))
        assertFalse("a tablet", SpeakerBass.fits(23, "mt8163", false))
        assertFalse(SpeakerBass.fits(23, null, false))
    }

    @Test fun startsWhereItWasChosenAndKeepsAChangedAndroidVolume() {
        assertEquals("as Android ships it", 15, SpeakerBass.startStep(speaker = 11, headphones = 10, untouched = 10))
        assertEquals("turned all the way up", 15, SpeakerBass.startStep(speaker = 15, headphones = 10, untouched = 10))
        assertEquals("silent stays silent", 0, SpeakerBass.startStep(speaker = 0, headphones = 10, untouched = 10))
        assertEquals("turned down", 8, SpeakerBass.startStep(speaker = 4, headphones = 10, untouched = 10))
    }

    @Test fun keepsAStepSomebodySet() {
        assertEquals(6, SpeakerBass.startStep(speaker = 11, headphones = 6, untouched = 10))
        assertEquals("the speaker's step can't be read", 10, SpeakerBass.startStep(speaker = -1, headphones = 10, untouched = 10))
    }
}
