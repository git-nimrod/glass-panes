package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of the camera's view that do not count, and "only notice something tall" (PresenceZone). */
class PresenceZoneTest {
    @Test fun noMarginsCountEverySquare() {
        assertTrue(PresenceZone.mask(PresenceZone.Zone(), 16, 12, 270).all { it })
        assertFalse(PresenceZone.Zone().any)
        assertTrue(PresenceZone.Zone(floor = 20).any)
    }

    @Test fun theFloorStripFollowsHowTheCameraIsTurned() {
        // the tested mirror: turned 270, so the upright picture's floor is the camera grid's left columns
        val m = PresenceZone.mask(PresenceZone.Zone(floor = 25), 16, 12, 270)
        assertEquals(144, m.count { it })                                  // a quarter of the 192 squares left out
        for (gy in 0 until 12) for (gx in 0 until 16) assertEquals("$gx,$gy", gx >= 4, m[gy * 16 + gx])
        // an upright camera: the floor is the grid's bottom rows
        val u = PresenceZone.mask(PresenceZone.Zone(floor = 25), 16, 12, 0)
        for (gy in 0 until 12) for (gx in 0 until 16) assertEquals("$gx,$gy", gy < 9, u[gy * 16 + gx])
        // the swipe grid gets the same strip
        assertEquals(768 * 3 / 4, PresenceZone.mask(PresenceZone.Zone(floor = 25), 32, 24, 270).count { it })
    }

    @Test fun theOtherMarginsLeaveOutTheirSides() {
        val left = PresenceZone.mask(PresenceZone.Zone(left = 25), 16, 12, 0)
        for (gy in 0 until 12) for (gx in 0 until 16) assertEquals("$gx,$gy", gx >= 4, left[gy * 16 + gx])
        val top = PresenceZone.mask(PresenceZone.Zone(top = 25, right = 25), 16, 12, 0)
        for (gy in 0 until 12) for (gx in 0 until 16) assertEquals("$gx,$gy", gy >= 3 && gx < 12, top[gy * 16 + gx])
        assertTrue(PresenceZone.Zone(45, 45, 45, 45).valid())
        assertFalse(PresenceZone.Zone(floor = 46).valid())
        assertFalse(PresenceZone.Zone(left = -1).valid())
    }

    @Test fun squaresOutsideTheZoneAreNotCompared() {
        val before = IntArray(32 * 24); val after = IntArray(32 * 24)
        after[5 * 32 + 1] = 200                                            // a change in the floor strip of a camera turned 270
        after[5 * 32 + 20] = 200                                           // and one higher up
        assertEquals(2, MotionFeatures.compare(before, after, 10).changed)
        val look = MotionFeatures.compare(before, after, 10, mask = PresenceZone.mask(PresenceZone.Zone(floor = 25), 32, 24, 270))
        assertEquals(1, look.changed)
        assertEquals(20, look.minX)
    }

    @Test fun onlySomethingTallTurnsPresenceOn() {
        // gesture setup measured the head a third of the way down the picture
        val head = 330
        assertTrue(PresenceZone.arrives(highest = 250, share = 0.03, headLine = head))      // someone walking in: reaches above the line
        assertTrue(PresenceZone.arrives(highest = 380, share = 0.03, headLine = head))      // just under it: within the slack
        assertFalse(PresenceZone.arrives(highest = 700, share = 0.03, headLine = head))     // a cat: all of it low in the picture
        assertTrue(PresenceZone.arrives(highest = 700, share = 0.15, headLine = head))      // low but big: someone close up
        assertFalse(PresenceZone.arrives(highest = -1, share = 0.0, headLine = head))       // nothing that counts moved
        assertTrue(PresenceZone.arrives(highest = 700, share = 0.03, headLine = 0))         // never measured: the rule cannot be used
        // each square's height in the upright picture, for a camera turned 270: the grid's right side is the top
        val up = PresenceZone.heights(16, 12, 270)
        assertTrue(up[15] < 50 && up[0] > 950)
    }
}
