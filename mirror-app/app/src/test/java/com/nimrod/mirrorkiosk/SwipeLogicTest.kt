package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Swipes from motion (the Nov 26 recording's detector) and stepping through the chosen panes. */
class SwipeLogicTest {
    /** Feed a stroke: looks [stepMs] apart, [changed] squares each, the centre going from [from] to [to]; returns what fired. */
    private fun stroke(d: SwipeLogic.Detector, t0: Long, from: Int, to: Int, looks: Int, stepMs: Long = 67, changed: Int = 30, tail: Boolean = true): List<Int> =
        (0 until looks).map { i -> d.update(t0 + i * stepMs, changed, from + (to - from) * i / (looks - 1)) }.filter { it != 0 } +
            (if (tail) still(d, t0 + (looks - 1) * stepMs) else emptyList())

    /** The hand stops: six looks with nothing in them (0.4 s) after [last]. A swipe is answered here, once the sweep is over. */
    private fun still(d: SwipeLogic.Detector, last: Long): List<Int> = (1..6).map { d.update(last + it * 67, 0, -1) }.filter { it != 0 }
    private fun still(s: SwipeLogic.Swipes, last: Long, up: Int = 400): List<Int> =
        (1..6).map { s.update(last + it * 67, 0, -1, -1, -1, false, up) }.filter { it != 0 }

    @Test fun aSwipeAcrossThePictureIsFound() {
        val d = SwipeLogic.Detector()
        assertEquals(listOf(1), stroke(d, 0, 200, 750, 8))           // 0.47 s across 55 % of the picture
        assertEquals(listOf(-1), stroke(d, 7000, 800, 250, 8))       // later, the other way
    }

    @Test fun someoneWalkingPastIsNotASwipeButSomeoneWhoStopsAndSweepsIs() {
        val d = SwipeLogic.Detector()
        // walking around: already moving for a second, then drifting across the picture
        (0 until 15).forEach { i -> d.update(i * 67L, 30, 100 + (i % 3) * 20) }
        val walk = (0 until 24).map { i -> d.update(1300L + i * 67, 30, 150 + i * 30) }.filter { it != 0 }
        assertEquals(emptyList<Int>(), walk)
        assertEquals(1, d.misses["kept_going"])          // far enough, but still walking the same way a second and a half on
        // someone walking into an empty view starts from calm: on low sensitivity only a quick sweep counts, so it is too slow
        val low = SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(hands = false, sensitivity = "low"))
        assertEquals(emptyList<Int>(), (0 until 30).map { i -> low.update(i * 67L, 30, 100 + i * 30, 90 + i * 30, 110 + i * 30, false, 400) }.filter { it != 0 })
        assertEquals(listOf(1), (0 until 8).map { i -> low.update(5000L + i * 67, 30, 200 + 550 * i / 7, 190 + 550 * i / 7, 210 + 550 * i / 7, false, 400) }.filter { it != 0 } + still(low, 5469))
        // then they stop (quiet looks for a second), and sweep: that counts
        (0 until 15).forEach { i -> d.update(3000L + i * 67, 1, 500) }
        assertEquals(listOf(-1), stroke(d, 4100, 800, 250, 8))
    }

    @Test fun theArmComingBackIsNotASwipe() {
        val d = SwipeLogic.Detector()
        // straight back: the arm turning round is what ends the sweep (so it counts there), and the way back counts for nothing
        assertEquals(listOf(1), stroke(d, 0, 200, 750, 8, tail = false) + stroke(d, 500, 750, 200, 8))
        assertEquals(1, d.misses["arm_back"])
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
        assertEquals(listOf(1), (0 until 8).map { i -> val p = 200 + 550 * i / 7; d.update(i * 67L, 160, p, p - 120, p + 120, false) }.filter { it != 0 } + still(d, 469))
    }

    @Test fun aWeakLookInTheMiddleDoesNotLoseTheSwipe() {
        val d = SwipeLogic.Detector()
        val fired = (0 until 8).map { i ->
            val p = 200 + 550 * i / 7
            if (i == 3 || i == 4) d.update(i * 67L, 2, -1) else d.update(i * 67L, 30, p)      // two looks of motion blur
        }.filter { it != 0 } + still(d, 469)
        assertEquals(listOf(1), fired)
    }

    @Test fun theLeadingEdgeCountsWhenTheCentreLags() {
        // the hand's edge sweeps 300 -> 820 while the shoulder keeps the centre near the middle
        val d = SwipeLogic.Detector()
        assertEquals(listOf(-1), (0 until 8).map { i -> val c = 560 - 120 * i / 7; val lo = 700 - 520 * i / 7; d.update(i * 67L, 40, c, lo, 760, false) }.filter { it != 0 } + still(d, 469))
    }

    @Test fun jitterDoesNotMakeOneSweepTwo() {
        val d = SwipeLogic.Detector()
        val path = listOf(200, 300, 260, 380, 330, 470, 430, 560, 520, 650, 610, 760)      // forward with little steps back
        assertEquals(listOf(1), path.mapIndexed { i, p -> d.update(i * 50L, 30, p) }.filter { it != 0 } + still(d, 550))
    }

    /** Feed [Swipes] a stroke: [looks] looks, [changed] squares, centre [from]..[to] sideways, at height [up] (0 top, 1000 floor). */
    private fun swipes(s: SwipeLogic.Swipes, t0: Long, from: Int, to: Int, looks: Int, changed: Int, up: Int, stepMs: Long = 67): List<Int> =
        (0 until looks).map { i -> val p = from + (to - from) * i / (looks - 1); s.update(t0 + i * stepMs, changed, p, p - 15, p + 15, false, up) }.filter { it != 0 } +
            still(s, t0 + (looks - 1) * stepMs, up)

    @Test fun aHandFlickAtChestHeightCounts() {
        // a hand across the room: 3 squares, a quarter of the picture in 0.33 s, at chest height. Only with "close only" off:
        val s = SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(closeOnly = false))
        assertEquals(listOf(1), swipes(s, 0, 400, 650, 6, changed = 3, up = 400))
        assertEquals(1, s.hands)
        // as shipped, a sweep that small is someone across the room, not someone at the mirror
        val near = SwipeLogic.Swipes()
        assertEquals(emptyList<Int>(), swipes(near, 0, 400, 650, 6, changed = 3, up = 400))
        assertEquals(1, near.hand.misses["far"])
        // the same flick made close to the mirror moves more squares, and counts
        assertEquals(listOf(1), swipes(SwipeLogic.Swipes(), 0, 400, 650, 6, changed = 14, up = 400))
    }

    @Test fun theSameFlickByTheFloorIsACatNotAHand() {
        val far = SwipeLogic.Tuning(closeOnly = false)
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(tuning = far), 0, 400, 650, 6, changed = 3, up = 900))
        // and a slow small drift at chest height is not a flick either
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(tuning = far), 0, 400, 650, 20, changed = 3, up = 400))
    }

    @Test fun anArmSweepCountsOnceThoughBothDetectorsSeeIt() {
        val s = SwipeLogic.Swipes()
        assertEquals(listOf(1), swipes(s, 0, 200, 750, 8, changed = 30, up = 450))
        assertEquals(emptyList<Int>(), swipes(s, 900, 750, 200, 8, changed = 30, up = 450))       // the arm coming back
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
        stroke(d, 5900, 750, 200, 8)                     // the arm coming back
        assertEquals(1, d.misses["arm_back"])
    }

    /** Owner, Dec 2: panes switched while people moved through the room. Walking is told from sweeping by how the stroke begins and
     *  ends, with no help from presence: a walker comes in at the picture's edge, keeps going, or leaves by the far edge. */
    @Test fun walkingThroughTheRoomIsNotASwipe() {
        // across the room, a small figure (20 squares, not head to feet) crosses the whole picture in 2 s, from an empty view
        val a = SwipeLogic.Detector()
        assertEquals(emptyList<Int>(), (0 until 30).map { i -> val p = 30 + 940 * i / 29; a.update(i * 67L, 20, p, maxOf(0, p - 30), minOf(1000, p + 30), false) }.filter { it != 0 } + still(a, 1943))
        assertEquals(1, a.misses["kept_going"])
        // walking up to the mirror: in from the side, half way across in a second, then standing still
        val b = SwipeLogic.Detector()
        assertEquals(emptyList<Int>(), (0 until 15).map { i -> val p = 30 + 470 * i / 14; b.update(i * 67L, 20, p, maxOf(0, p - 30), p + 30, false) }.filter { it != 0 } + still(b, 938))
        assertEquals(1, b.misses["came_in"])
        // walking away: stood still in the middle, then out of the picture and gone
        val c = SwipeLogic.Detector()
        assertEquals(emptyList<Int>(), (0 until 12).map { i -> val p = 500 + 480 * i / 11; c.update(i * 67L, 20, p, p - 30, minOf(1000, p + 30), false) }.filter { it != 0 } + still(c, 737))
        assertEquals(1, c.misses["walked_out"])
        // but a close arm that sweeps out of the picture and comes back is still a swipe (it counts as the arm turns round)
        val d = SwipeLogic.Detector()
        val out = (0 until 8).map { i -> val p = 300 + 600 * i / 7; d.update(i * 67L, 160, p, p - 150, minOf(1000, p + 150), false) }
        val back = (0 until 6).map { i -> val p = 900 - 500 * i / 5; d.update(536L + i * 67, 160, p, p - 150, minOf(1000, p + 150), false) }
        assertEquals(listOf(1), (out + back).filter { it != 0 } + still(d, 871))
        // the hand detector: a far-away walker is a few squares at chest height drifting across; it is not a flick
        val s = SwipeLogic.Swipes()
        assertEquals(emptyList<Int>(), (0 until 30).map { i -> val p = 200 + 700 * i / 29; s.update(i * 67L, 4, p, p - 15, p + 15, false, 400) }.filter { it != 0 } + still(s, 1943))
        assertEquals(1, s.hand.misses["kept_going"])
    }

    /** The gesture zone (owner, Dec 2): swipes are for someone in front of the mirror, presence for the whole room. */
    @Test fun aSweepMustBeginInsideTheBandAndGoStillAfterwards() {
        // begins 8 % in from the side: outside the middle 80 % of the picture
        val s = SwipeLogic.Swipes()
        assertEquals(emptyList<Int>(), swipes(s, 0, 80, 600, 8, changed = 30, up = 900))
        assertEquals(1, s.arm.misses["outside"])
        // the band opened to the whole picture: the same sweep counts
        assertEquals(listOf(1), swipes(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 100)), 0, 80, 600, 8, changed = 30, up = 900))
        // a narrow band (the middle half) turns away a sweep that begins a fifth of the way in
        assertEquals(emptyList<Int>(), swipes(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 50)), 0, 200, 750, 8, changed = 30, up = 900))
        // far enough, but then it never goes still: four squares keep flickering (someone far off, still walking)
        val d = SwipeLogic.Detector()
        val fired = stroke(d, 0, 200, 750, 8, tail = false) + (1..14).map { d.update(469L + it * 67, 4, -1) }.filter { it != 0 }
        assertEquals(emptyList<Int>(), fired)
        assertEquals(1, d.misses["still_moving"])
    }

    /** Feed [SwipeLogic.Swipes] a stroke up or down the picture: the height going [from]..[to] (0 top, 1000 floor), the sideways centre [p0]..[p1]. */
    private fun upDown(s: SwipeLogic.Swipes, t0: Long, from: Int, to: Int, looks: Int = 6, p0: Int = 500, p1: Int = 500, changed: Int = 30): List<Int> =
        (0 until looks).map { i ->
            val up = from + (to - from) * i / (looks - 1); val p = p0 + (p1 - p0) * i / (looks - 1)
            s.update(t0 + i * 67L, changed, p, p - 20, p + 20, false, up, up - 40, up + 40, false)
        }.filter { it != 0 }

    @Test fun swipesUpAndDownWhenTheyAreSwitchedOn() {
        val on = SwipeLogic.Tuning(upDown = true)
        // a hand raised from waist to head height in a third of a second, then still: up (-2). Lowered again later: down (+2)
        val s = SwipeLogic.Swipes(tuning = on)
        assertEquals(listOf(-2), upDown(s, 0, 700, 250) + still(s, 335, up = 250))
        assertEquals(listOf(2), upDown(s, 3000, 250, 700) + still(s, 3335, up = 700))
        assertEquals(2, s.upDowns)
        // not looked for unless the owner switched it on
        val off = SwipeLogic.Swipes()
        assertEquals(emptyList<Int>(), upDown(off, 0, 700, 250) + still(off, 335, up = 250))
        // a diagonal is neither: up, but also a fifth of the picture sideways
        val diag = SwipeLogic.Swipes(tuning = on)
        assertEquals(emptyList<Int>(), upDown(diag, 0, 700, 250, p0 = 400, p1 = 620) + still(diag, 335, up = 250))
        assertEquals(1, diag.vert.misses["diagonal"])
        // a hand raised and then busy (hair, a collar) never stops: not a swipe
        val busy = SwipeLogic.Swipes(tuning = on)
        val fiddling = upDown(busy, 0, 700, 250) + (1..8).map { busy.update(335L + it * 67, 30, 500, 480, 520, false, 250, 210, 290, false) }.filter { it != 0 }
        assertEquals(emptyList<Int>(), fiddling)
        assertEquals(1, busy.vert.misses["still_moving"])
        // raising the arm on the way to a sideways sweep is the sweep, not a swipe up
        val both = SwipeLogic.Swipes(tuning = on)
        val raise = upDown(both, 0, 700, 400, looks = 4)
        val sweep = (0 until 8).map { i -> val p = 300 + 500 * i / 7; both.update(268L + i * 67, 30, p, p - 20, p + 20, false, 400, 360, 440, false) }.filter { it != 0 }
        assertEquals(emptyList<Int>(), (raise + sweep + still(both, 737)).filter { it == 2 || it == -2 })
        // as the person made it
        assertEquals("up", Gestures.direction(-2, mirrored = false))
        assertEquals("down", Gestures.direction(2, mirrored = true))
        assertEquals("left", Gestures.direction(1, mirrored = false))
        assertEquals("right", Gestures.direction(1, mirrored = true))
        // the up-and-down spread on a camera turned 270: the picture's top is the camera grid's right side
        assertEquals(Triple(657, 875, false), SwipeLogic.spreadUp(4, 10, 6, 11, 270))
        assertEquals(null, SwipeLogic.spreadUp(-1, -1, -1, -1, 270))
    }

    /** Read from the tested mirror on Dec 2: its owner stands so close (shoulders half the picture) that "a body, not an arm"
     *  turned away 7 of 11 real sweeps. With the pose check vouching for a standing person, that rule steps back. */
    @Test fun someoneStandingCloseSweepsMoreSquaresThanABodyUsedTo() {
        fun closeSweep(s: SwipeLogic.Swipes) = (0 until 8).map { i -> val p = 250 + 500 * i / 7; s.update(i * 67L, 240, p, p - 150, p + 150, true, 900) }.filter { it != 0 } + still(s, 469, up = 900)
        // no pose check: 240 squares over the whole height is a body
        val plain = SwipeLogic.Swipes()
        assertEquals(emptyList<Int>(), closeSweep(plain))
        assertEquals(240, plain.arm.bodyPeak)
        // the pose check on, shoulders measured at 486: it is this person's arm
        assertEquals(listOf(1), closeSweep(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(standing = 486))))
        // the whole picture changing at once is still not a swipe
        val lamp = SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(standing = 486))
        assertEquals(emptyList<Int>(), (0 until 8).map { i -> val p = 250 + 500 * i / 7; lamp.update(i * 67L, 600, p, 0, 1000, true, 900) }.filter { it != 0 } + still(lamp, 469, up = 900))
    }

    /** Read from the tested mirror on Dec 3: with the pose check on, his cleanest sweeps began at the picture's side (93-98 % across)
     *  and the middle-half band turned every one away as "outside". The pose check already holds the person to the middle. */
    @Test fun withThePoseCheckASweepMayBeginAtThePicturesSide() {
        fun fromTheSide(s: SwipeLogic.Swipes) = (0 until 8).map { i -> val p = 900 - 600 * i / 7; s.update(i * 67L, 60, p, p - 40, p + 40, false, 900) }.filter { it != 0 } + still(s, 469, up = 900)
        // no pose check, the middle half: outside
        val plain = SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 50))
        assertEquals(emptyList<Int>(), fromTheSide(plain))
        assertEquals(1, plain.arm.misses["outside"])
        // the pose check vouching: it counts
        assertEquals(listOf(-1), fromTheSide(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 50, standing = 426))))
        // an area the person marked in gesture setup still holds
        val marked = SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 50, standing = 426, bandLo = 200, bandHi = 800))
        assertEquals(emptyList<Int>(), fromTheSide(marked))
        assertEquals(1, marked.arm.misses["outside"])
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
        // a pane deleted in Home Assistant after it went into the list is skipped, so neither end of the list gets stuck on it
        val saved = listOf("ang", "morning", "house", "demo_mara_minimal")
        val kept = Gestures.existing(saved, listOf("house", "mirror", "ang", "morning"))
        assertEquals(listOf("ang", "morning", "house"), kept)
        assertEquals("ang", Gestures.step(kept, "house", next = true))
        assertEquals("house", Gestures.step(kept, "ang", next = false))
        assertEquals(saved, Gestures.existing(saved, null))                       // Home Assistant not reached: keep the list
        assertEquals(emptyList<String>(), Gestures.existing(listOf("gone"), listOf("ang")))
        assertEquals(listOf("ang", "morning"), Gestures.parsePanes("ang, morning"))
        assertEquals(emptyList<String>(), Gestures.parsePanes(""))
        assertNull(Gestures.parsePanes("Ang"))
        assertNull(Gestures.parsePanes("a\"b"))
    }
}
