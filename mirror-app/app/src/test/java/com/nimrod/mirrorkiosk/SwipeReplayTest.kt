package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The swipe rules, run again over looks recorded at a mirror (SwipeReplay), and the pieces added from the Dec 2 research report:
 * the record of every stroke, arming by a person standing still, the time-based minimum and the noise the picture has by itself.
 *
 * Recordings live in src/test/resources/gesture-replays as JSON: {"label": "...", "tuning": {...}, "rows": [[...], ...]} with
 * "swipes" (exactly this many must be found) or "max_swipes" (a recording of ordinary life: no more than this many).
 */
class SwipeReplayTest {
    private fun row(t: Int, changed: Int, pos: Int, tall: Boolean = false, up: Int = 900) =
        intArrayOf(t, changed, pos, pos - 20, pos + 20, if (tall) 1 else 0, up, up - 40, up + 40, 0, 10, 120, 6)
    private fun quiet(from: Int, looks: Int) = (1..looks).map { intArrayOf(from + it * 67, 0, -1, -1, -1, 0, -1, -1, -1, 0, 10, 120, 6) }

    @Test fun recordedLooksGiveTheSameAnswerAgain() {
        val sweep = (0 until 8).map { i -> row(1000 + i * 67, 30, 250 + 500 * i / 7) }
        val rows = quiet(0, 12) + sweep + quiet(1469, 8)
        val r = SwipeReplay.run(rows)
        assertEquals(listOf(1), r.events.map { it.dir })
        assertEquals(1, r.byResult["swipe"])
        // the same looks, with a rule moved: a sweep this long no longer counts on "low"
        val low = SwipeReplay.run(rows, SwipeLogic.Tuning(sensitivity = "low", armTravel = 500))
        assertTrue(low.events.isEmpty())
        assertEquals("short", low.records.first { it.detector == "arm" }.result)
    }

    @Test fun everyStrokeSaysWhatBecameOfIt() {
        val seen = ArrayList<SwipeLogic.StrokeRecord>()
        val s = SwipeLogic.Swipes()
        s.record { seen.add(it) }
        // a body: many squares over the whole height, half way across
        for (i in 0 until 6) { val p = 200 + 400 * i / 5; s.update(i * 67L, if (i < 4) 60 else 240, p, p - 100, p + 100, i >= 4, 900) }
        val body = seen.first { it.detector == "arm" }
        assertEquals("body", body.result)
        assertEquals(1, body.dir)
        assertTrue(body.travel >= 175 && body.peak >= 60)
        // a sweep that counts is recorded too, with how far and how long
        seen.clear()
        for (i in 0 until 8) { val p = 250 + 500 * i / 7; s.update(3000L + i * 67, 30, p, p - 20, p + 20, false, 900) }
        for (i in 1..6) s.update(3469L + i * 67, 0, -1, -1, -1, false, 900)
        val swipe = seen.first { it.result == "swipe" }
        assertEquals("arm", swipe.detector)
        assertTrue(swipe.travel >= 450 && swipe.durMs in 300..600 && swipe.start in 200..300)
    }

    @Test fun twoLooksAreEnoughWhenTheCameraIsSlow() {
        // a dim room: 7.5 looks a second, and a quick sweep is three of them at best. Two looks 266 ms apart now count.
        fun dim(d: SwipeLogic.Detector) = listOf(d.update(0, 30, 250), d.update(133, 30, 450), d.update(266, 30, 760)).filter { it != 0 } +
            (1..4).map { d.update(266L + it * 133, 0, -1) }.filter { it != 0 }
        assertEquals(listOf(1), dim(SwipeLogic.Detector(minLooks = 4)))                    // three looks, but they span 266 ms
        assertEquals(emptyList<Int>(), dim(SwipeLogic.Detector(minLooks = 4, minSpanMs = 400)))
        // two looks a twentieth of a second apart are still a flicker, not a sweep
        val flick = SwipeLogic.Detector()
        assertEquals(emptyList<Int>(), listOf(flick.update(0, 30, 250), flick.update(50, 30, 760)).filter { it != 0 } + (1..5).map { flick.update(50L + it * 67, 0, -1) }.filter { it != 0 })
    }

    @Test fun swipesAreArmedBySomeoneStandingStill() {
        fun at(centre: Int, wide: Int = 400) = PoseLogic.Shoulders(wide, centre, 200)
        val a = PoseLogic.Arming()
        assertFalse(a.armed(0))
        a.look(0, at(500), 240, 100, 900)
        assertFalse(a.armed(0))                                  // one look is not standing still yet
        a.look(1000, at(510), 240, 100, 900)
        assertTrue(a.armed(1000))                                // the same place a second later: armed
        assertTrue(a.still(at(520)))                             // the shoulders are where they were: an arm moved
        assertFalse(a.still(at(700)))                            // the whole body went sideways
        assertFalse(a.still(null))
        assertTrue(a.armed(5000)); assertFalse(a.armed(6000))    // it lapses 4.5 s after the last look that confirmed it
        // someone walking through is never at the same place twice
        val w = PoseLogic.Arming()
        for (i in 0..5) w.look(i * 1000L, at(150 + i * 140), 240, 100, 900)
        assertFalse(w.armed(5000))
        // standing in the right place but too far away, or off to the side, does not arm
        val far = PoseLogic.Arming()
        far.look(0, at(500, wide = 150), 240, 100, 900); far.look(1000, at(500, wide = 150), 240, 100, 900)
        assertFalse(far.armed(1000))
        // two looks too close together say nothing about standing still
        val quick = PoseLogic.Arming()
        quick.look(0, at(500), 240, 100, 900); quick.look(150, at(500), 240, 100, 900)
        assertFalse(quick.armed(150))
        quick.look(600, at(500), 240, 100, 900)
        assertTrue(quick.armed(600))
        // the person leaves: the next look that finds nobody starts it over, and it lapses
        a.look(7000, null, 240, 100, 900); a.look(8000, at(500), 240, 100, 900)
        assertFalse(a.armed(8000))
    }

    /** From the first real session on the tested mirror (Dec 2): 19 sweeps turned away as "moving" and 5 as "came_in", 8 counted. */
    @Test fun flickingThroughPanesDoesNotNeedALongPauseAndAStandingPersonMayStartAtTheEdge() {
        fun sweep(s: SwipeLogic.Swipes, t0: Long, from: Int, to: Int) = (0 until 8).map { i -> val p = from + (to - from) * i / 7; s.update(t0 + i * 67, 30, p, p - 20, p + 20, false, 900) }.filter { it != 0 } +
            (1..4).map { s.update(t0 + 469 + it * 67, 0, -1, -1, -1, false, 900) }.filter { it != 0 }
        // one sweep, the arm comes back, and 0.3 s later the next sweep the same way: both count, the way back does not
        val s = SwipeLogic.Swipes()
        assertEquals(listOf(1), sweep(s, 0, 250, 750))
        assertEquals(emptyList<Int>(), sweep(s, 800, 750, 250))                       // the arm coming back
        assertEquals(listOf(1), sweep(s, 1900, 250, 750))                             // 0.36 s after it settled
        assertEquals(0, s.arm.misses["moving"])
        // with nothing counted lately, 0.36 s of stillness is still not enough: someone moving about
        val cold = SwipeLogic.Swipes()
        (0 until 12).forEach { i -> cold.update(i * 67L, 30, 500 + (i % 2) * 20, 480, 540, false, 900) }
        (1..5).forEach { cold.update(737L + it * 67, 0, -1, -1, -1, false, 900) }
        assertEquals(emptyList<Int>(), sweep(cold, 1150, 250, 750))
        assertEquals(1, cold.arm.misses["moving"])
        // a sweep that begins at the picture's edge: someone coming into view, unless the pose check vouches for a person standing there
        fun fromEdge(t: SwipeLogic.Swipes) = (0 until 8).map { i -> val p = 60 + 500 * i / 7; t.update(i * 67L, 30, p, maxOf(0, p - 60), p + 60, false, 900) }.filter { it != 0 } +
            (1..4).map { t.update(469L + it * 67, 0, -1, -1, -1, false, 900) }.filter { it != 0 }
        val plain = SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 100))
        assertEquals(emptyList<Int>(), fromEdge(plain)); assertEquals(1, plain.arm.misses["came_in"])
        assertEquals(listOf(1), fromEdge(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 100, standing = 382))))
        // hand flicks switched off are not looked for at all
        val noHands = SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(hands = false, closeOnly = false))
        (0 until 6).forEach { i -> val p = 400 + 250 * i / 5; noHands.update(i * 67L, 3, p, p - 15, p + 15, false, 400) }
        assertTrue(noHands.hand.misses.values.all { it == 0 })
    }

    /** Tested mirror, Dec 2: "the animations don't necessarily go in the right direction". The records showed a sweep counted, the
     *  arm held out two seconds, and its way back counted as a swipe the other way, so the pane slid back. */
    @Test fun anArmHeldOutAndThenBroughtBackIsNotASwipeTheOtherWay() {
        fun sweep(s: SwipeLogic.Swipes, t0: Long, from: Int, to: Int) = (0 until 8).map { i -> val p = from + (to - from) * i / 7; s.update(t0 + i * 67, 30, p, p - 20, p + 20, false, 900) }.filter { it != 0 } +
            (1..4).map { s.update(t0 + 469 + it * 67, 0, -1, -1, -1, false, 900) }.filter { it != 0 }
        val s = SwipeLogic.Swipes()
        assertEquals(listOf(1), sweep(s, 0, 160, 570))
        assertEquals(emptyList<Int>(), sweep(s, 2400, 540, 170))             // 1.9 s later, from where the sweep ended: the arm coming home
        assertEquals(1, s.arm.misses["arm_back"])
        assertEquals(listOf(-1), sweep(s, 4000, 560, 150))                   // the arm is home now: this one is meant
        // a swipe the other way that starts somewhere else (the other arm, the other side) counts straight away
        val t = SwipeLogic.Swipes()
        assertEquals(listOf(1), sweep(t, 0, 160, 570))
        assertEquals(listOf(-1), sweep(t, 2400, 850, 400))
    }

    @Test fun setupNeverLearnsASweepLongerThanItsCap() {
        fun y(dir: Int, ms: Int) = GestureSetup.Capture(null, GestureSetup.Stroke('y', dir, 500, ms, 6, 30, 500))
        // slow sweeps (1.7 s) would give 2.5 s; the cap is 1.5 s
        val f = GestureSetup.fitManual(mapOf("arm_left" to List(8) { y(1, 1700) }, "arm_right" to List(8) { y(-1, 1700) }), 270, false, emptyList())
        assertTrue(f.ok)
        assertEquals(GestureSetup.ARM_MS_MAX, f.armMs)
        // and two slow ones among ten quick ones no longer set the time at all (the 75th percentile, not the 90th)
        val g = GestureSetup.fitManual(mapOf("arm_left" to List(8) { y(1, 400) } + List(2) { y(1, 1600) }, "arm_right" to List(10) { y(-1, 400) }), 270, false, emptyList())
        assertEquals(600, g.armMs)
        assertEquals(listOf("arm_left", "arm_right", "up", "down"), GestureSetup.GESTURES.map { it.id })      // major movements only
    }

    @Test fun theNoiseThePictureHasByItselfIsMeasured() {
        val before = IntArray(32 * 24) { 100 }
        val after = IntArray(32 * 24) { 100 + (it % 3) }           // every square wobbles by 0, 1 or 2: on average 1 from the shift
        val still = MotionFeatures.compare(before, after, 10)
        assertEquals(0, still.changed)
        assertTrue("noise " + still.noise, still.noise in 5..9)   // about two thirds of a step, in tenths
        after[5 * 32 + 20] = 200                                   // one square really moved: it is not part of the noise
        val moved = MotionFeatures.compare(before, after, 10)
        assertEquals(1, moved.changed)
        assertTrue(moved.noise in 5..9)
    }

    @Test fun recordingsKeptBesideTheTestsStillGiveWhatTheyShould() {
        val dir = File("src/test/resources/gesture-replays")
        val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: emptyList()
        for (f in files) {
            @Suppress("UNCHECKED_CAST")
            val doc = com.nimrod.mirrorkiosk.pane.Json.parse(f.readText()) as Map<String, Any?>
            val rows = (doc["rows"] as List<*>).map { r -> (r as List<*>).map { (it as Number).toInt() }.toIntArray() }
            val t = doc["tuning"] as? Map<*, *> ?: emptyMap<String, Any?>()
            fun int(k: String) = (t[k] as? Number)?.toInt()
            val tuning = SwipeLogic.Tuning(
                arms = t["arms"] as? Boolean ?: true, hands = t["hands"] as? Boolean ?: true, sensitivity = t["sensitivity"] as? String ?: "normal",
                armTravel = int("arm_travel"), armMs = int("arm_ms"), handTravel = int("hand_travel"), handMs = int("hand_ms"),
                band = int("band") ?: 80, closeOnly = t["close_only"] as? Boolean ?: true, upDown = (t["up_down"] as? String ?: "off") != "off",
                upTravel = int("up_travel"), upMs = int("up_ms"), standing = int("pose_shoulders")?.takeIf { it > 0 && t["pose_check"] == true },
                bandLo = int("band_lo"), bandHi = int("band_hi"))
            val found = SwipeReplay.run(rows, tuning).events.size
            (doc["swipes"] as? Number)?.let { assertEquals(f.name + " (" + doc["label"] + ")", it.toInt(), found) }
            (doc["max_swipes"] as? Number)?.let { assertTrue(f.name + " (" + doc["label"] + "): " + found + " swipes", found <= it.toInt()) }
        }
    }
}
