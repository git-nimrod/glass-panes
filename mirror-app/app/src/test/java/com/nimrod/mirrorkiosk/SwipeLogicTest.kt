package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Swipes from motion (the Nov 26 recording's detector) and stepping through the chosen panes. */
class SwipeLogicTest {
    /** Feed a stroke: looks [stepMs] apart, [changed] squares each, the centre going from [from] to [to]; returns what fired. */
    private fun stroke(d: SwipeLogic.Detector, t0: Long, from: Int, to: Int, looks: Int, stepMs: Long = 67, changed: Int = 30): List<Int> =
        (0 until looks).map { i -> d.update(t0 + i * stepMs, changed, from + (to - from) * i / (looks - 1)) }.filter { it != 0 }

    @Test fun aSwipeAcrossThePictureIsFound() {
        val d = SwipeLogic.Detector()
        assertEquals(listOf(1), stroke(d, 0, 200, 750, 8))           // 0.47 s across 55 % of the picture
        assertEquals(listOf(-1), stroke(d, 3000, 800, 250, 8))       // later, the other way
    }

    @Test fun someoneWalkingPastIsNotASwipeButSomeoneWhoStopsAndSweepsIs() {
        val d = SwipeLogic.Detector()
        // walking around: already moving for a second, then drifting across the picture
        (0 until 15).forEach { i -> d.update(i * 67L, 30, 100 + (i % 3) * 20) }
        val walk = (0 until 24).map { i -> d.update(1300L + i * 67, 30, 150 + i * 30) }.filter { it != 0 }
        assertEquals(emptyList<Int>(), walk)
        assertEquals(1, d.misses["moving"])
        // someone walking into an empty view starts from calm: on low sensitivity only a quick sweep counts, so it is too slow
        val low = SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(hands = false, sensitivity = "low"))
        assertEquals(emptyList<Int>(), (0 until 30).map { i -> low.update(i * 67L, 30, 100 + i * 30, 90 + i * 30, 110 + i * 30, false, 400) }.filter { it != 0 })
        assertEquals(listOf(1), (0 until 8).map { i -> low.update(5000L + i * 67, 30, 200 + 550 * i / 7, 190 + 550 * i / 7, 210 + 550 * i / 7, false, 400) }.filter { it != 0 })
        // then they stop (quiet looks for a second), and sweep: that counts
        (0 until 15).forEach { i -> d.update(3000L + i * 67, 1, 500) }
        assertEquals(listOf(-1), stroke(d, 4100, 800, 250, 8))
    }

    @Test fun theArmComingBackIsNotASwipe() {
        val d = SwipeLogic.Detector()
        assertEquals(listOf(1), stroke(d, 0, 200, 750, 8))
        assertEquals(emptyList<Int>(), stroke(d, 500, 750, 200, 8))  // straight back
        // a real swipe back, a while later, does count
        assertEquals(listOf(-1), stroke(d, 2500, 750, 200, 8))
    }

    @Test fun slowMovesShortMovesAndBodiesAreNot() {
        assertEquals(emptyList<Int>(), stroke(SwipeLogic.Detector(), 0, 200, 750, 45, stepMs = 67))      // 3 s: leaning, not swiping
        assertEquals(emptyList<Int>(), stroke(SwipeLogic.Detector(), 0, 400, 650, 8))                    // a quarter of the picture
        assertEquals(emptyList<Int>(), stroke(SwipeLogic.Detector(), 0, 200, 750, 8, changed = 3))       // too little moved
        assertEquals(emptyList<Int>(), stroke(SwipeLogic.Detector(), 0, 200, 750, 2))                    // two looks: a flicker
        // walking past: many squares, head to feet
        val d = SwipeLogic.Detector()
        assertEquals(emptyList<Int>(), (0 until 8).map { i -> val p = 100 + 800 * i / 7; d.update(i * 67L, 150, p, p - 150, p + 150, true) }.filter { it != 0 })
        // the whole room at once (a lamp): far too many squares to be an arm, tall or not
        val e = SwipeLogic.Detector()
        assertEquals(emptyList<Int>(), (0 until 8).map { i -> val p = 200 + 550 * i / 7; e.update(i * 67L, 400, p, 0, 1000, false) }.filter { it != 0 })
    }

    @Test fun aCloseArmIsStillAnArm() {
        // someone close to the mirror moves more squares with one arm than the old fixed 100, but not over their whole height
        val d = SwipeLogic.Detector()
        assertEquals(listOf(1), (0 until 8).map { i -> val p = 200 + 550 * i / 7; d.update(i * 67L, 160, p, p - 120, p + 120, false) }.filter { it != 0 })
    }

    @Test fun aWeakLookInTheMiddleDoesNotLoseTheSwipe() {
        val d = SwipeLogic.Detector()
        val fired = (0 until 8).map { i ->
            val p = 200 + 550 * i / 7
            if (i == 3 || i == 4) d.update(i * 67L, 2, -1) else d.update(i * 67L, 30, p)      // two looks of motion blur
        }.filter { it != 0 }
        assertEquals(listOf(1), fired)
    }

    @Test fun theLeadingEdgeCountsWhenTheCentreLags() {
        // the hand's edge sweeps 300 -> 820 while the shoulder keeps the centre near the middle
        val d = SwipeLogic.Detector()
        assertEquals(listOf(-1), (0 until 8).map { i -> val c = 560 - 120 * i / 7; val lo = 700 - 520 * i / 7; d.update(i * 67L, 40, c, lo, 760, false) }.filter { it != 0 })
    }

    @Test fun jitterDoesNotMakeOneSweepTwo() {
        val d = SwipeLogic.Detector()
        val path = listOf(200, 300, 260, 380, 330, 470, 430, 560, 520, 650, 610, 760)      // forward with little steps back
        assertEquals(listOf(1), path.mapIndexed { i, p -> d.update(i * 50L, 30, p) }.filter { it != 0 })
    }

    /** Feed [Swipes] a stroke: [looks] looks, [changed] squares, centre [from]..[to] sideways, at height [up] (0 top, 1000 floor). */
    private fun swipes(s: SwipeLogic.Swipes, t0: Long, from: Int, to: Int, looks: Int, changed: Int, up: Int, stepMs: Long = 67): List<Int> =
        (0 until looks).map { i -> val p = from + (to - from) * i / (looks - 1); s.update(t0 + i * stepMs, changed, p, p - 15, p + 15, false, up) }.filter { it != 0 }

    @Test fun aHandFlickAtChestHeightCounts() {
        // a hand across the room: 3 squares, a quarter of the picture in 0.33 s, at chest height
        val s = SwipeLogic.Swipes()
        assertEquals(listOf(1), swipes(s, 0, 400, 650, 6, changed = 3, up = 400))
        assertEquals(1, s.hands)
    }

    @Test fun theSameFlickByTheFloorIsACatNotAHand() {
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(), 0, 400, 650, 6, changed = 3, up = 900))
        // and a slow small drift at chest height is not a flick either
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(), 0, 400, 650, 20, changed = 3, up = 400))
    }

    @Test fun anArmSweepCountsOnceThoughBothDetectorsSeeIt() {
        val s = SwipeLogic.Swipes()
        assertEquals(listOf(1), swipes(s, 0, 200, 750, 8, changed = 30, up = 450))
        assertEquals(emptyList<Int>(), swipes(s, 540, 750, 200, 8, changed = 30, up = 450))       // the arm coming back
        assertEquals(listOf(-1), swipes(s, 3000, 750, 200, 8, changed = 30, up = 450))          // a real one back, later
        assertEquals(400, SwipeLogic.vertical(600, 100, 270))                                    // the camera turned like the tested mirror
    }

    @Test fun theOwnersTuningSwitchesKindsOffAndChangesTheReach() {
        // hand flicks off: the small flick at chest height no longer counts
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(hands = false)), 0, 400, 650, 6, changed = 3, up = 400))
        // arm sweeps off: a big sweep low down (outside the hand's band) no longer counts
        assertEquals(listOf(1), swipes(SwipeLogic.Swipes(), 0, 200, 750, 8, changed = 30, up = 900))
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(arms = false)), 0, 200, 750, 8, changed = 30, up = 900))
        // a 300-long sweep: too short normally (350), enough at high (280), and never at low (437)
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(), 0, 250, 550, 8, changed = 30, up = 900))
        assertEquals(listOf(1), swipes(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(sensitivity = "high")), 0, 250, 550, 8, changed = 30, up = 900))
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(sensitivity = "low")), 0, 200, 600, 8, changed = 30, up = 900))
    }

    @Test fun nearMissesAreCountedByReason() {
        val d = SwipeLogic.Detector()
        stroke(d, 0, 400, 650, 8)                        // a quarter of the picture
        d.update(2000, 30, 500)                          // later: the gap ends the short stroke
        assertEquals(1, d.misses["short"])
        assertEquals(listOf(1), stroke(d, 5000, 200, 750, 8))
        stroke(d, 5540, 750, 200, 8)                     // the arm coming back
        assertEquals(1, d.misses["arm_back"])
    }

    @Test fun aGapBreaksTheStroke() {
        val d = SwipeLogic.Detector()
        d.update(0, 30, 200); d.update(67, 30, 300)
        d.update(600, 30, 500); d.update(667, 30, 600)                // a 0.5 s gap: a new stroke from 500
        assertEquals(0, d.update(733, 30, 700))
    }

    @Test fun sidewaysFollowsHowTheCameraIsTurned() {
        // the tested mirror: turned 270, so the person's sideways line is the camera grid's y
        assertEquals(300, SwipeLogic.sideways(800, 300, 270))
        assertEquals(700, SwipeLogic.sideways(800, 300, 90))
        assertEquals(800, SwipeLogic.sideways(800, 300, 0))
        assertEquals(200, SwipeLogic.sideways(800, 300, 180))
        assertEquals(-1, SwipeLogic.sideways(-1, -1, 270))
        // a normal camera: moving to the picture's right is moving to the person's left
        assertEquals(-1, SwipeLogic.personDir(1, mirrored = false))
        // the spread along the sideways line, and whether it covers the person's height (camera x on a camera turned 270)
        assertEquals(Triple(250, 500, false), SwipeLogic.spread(4, 10, 6, 11, 270))
        assertEquals(Triple(500, 750, true), SwipeLogic.spread(0, 31, 6, 11, 90))
        assertEquals(null, SwipeLogic.spread(-1, -1, -1, -1, 270))
        assertEquals(1, SwipeLogic.personDir(1, mirrored = true))
    }

    @Test fun swipesStepThroughTheChosenPanes() {
        val list = listOf("ang", "morning", "radar_test")
        assertEquals("radar_test", Gestures.step(list, "morning", next = true))
        assertEquals("ang", Gestures.step(list, "radar_test", next = true))      // round again
        assertEquals("radar_test", Gestures.step(list, "ang", next = false))
        assertEquals("ang", Gestures.step(list, "camera_test", next = true))     // not in the list: start at the first
        assertEquals("radar_test", Gestures.step(list, null, next = false))
        assertNull(Gestures.step(emptyList(), "ang", next = true))
        assertEquals(listOf("ang", "morning"), Gestures.parsePanes("ang, morning"))
        assertEquals(emptyList<String>(), Gestures.parsePanes(""))
        assertNull(Gestures.parsePanes("Ang"))
        assertNull(Gestures.parsePanes("a\"b"))
    }
}
