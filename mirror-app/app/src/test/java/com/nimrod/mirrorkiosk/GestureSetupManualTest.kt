package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gesture setup, one sweep at a time (GestureSetup.Manual and fitManual): only kept sweeps are learned from. */
class GestureSetupManualTest {
    private val still = GestureSetup.Axes(0, -1, -1, -1, -1, -1, -1)
    private var t = 0L

    /** Nothing moves for [ms]. */
    private fun quiet(m: GestureSetup.Manual, ms: Long) { val end = t + ms; while (t < end) { t += 67; m.look(t, still) } }

    /** The hand goes across the camera's y axis from [from] to [to] (the sideways line of a camera turned 270) in [looks] looks. */
    private fun sweepY(m: GestureSetup.Manual, from: Int, to: Int, looks: Int = 8, changed: Int = 30) {
        for (i in 0 until looks) { t += 67; val y = from + (to - from) * i / (looks - 1); m.look(t, GestureSetup.Axes(changed, 500, 450, 550, y, y - 40, y + 40)) }
    }

    @Test fun oneSweepIsCaughtAndNothingCountsUntilItIsKept() {
        val m = GestureSetup.Manual()
        assertEquals(GestureSetup.Manual.Phase.PICK, m.phase)
        assertFalse(m.pick("wave", t))
        assertTrue(m.pick("arm_left", t))
        assertEquals(GestureSetup.Manual.Phase.SETTLE, m.phase)
        quiet(m, 700)                                   // stood still: now it is armed
        assertEquals(GestureSetup.Manual.Phase.GO, m.phase)
        sweepY(m, 250, 800)                             // the sweep
        sweepY(m, 800, 250)                             // and the arm coming back: one sweep, not two
        assertEquals(GestureSetup.Manual.Phase.GO, m.phase)
        quiet(m, 600)
        assertEquals(GestureSetup.Manual.Phase.CAUGHT, m.phase)
        val c = m.caught!!.on('y')!!
        assertEquals(1, c.dir)                          // the first of the two: the sweep itself
        assertTrue("travel " + c.travel, c.travel >= 450)
        assertEquals(0, m.count("arm_left"))            // caught is not kept
        sweepY(m, 300, 700)                             // whatever moves now (a hand going up to the head) is ignored
        assertEquals(GestureSetup.Manual.Phase.CAUGHT, m.phase)
        assertTrue(m.keep(t))
        assertEquals(1, m.count("arm_left"))
        assertEquals(GestureSetup.Manual.Phase.SETTLE, m.phase)
        assertFalse(m.keep(t))                          // nothing waiting
    }

    @Test fun aSweepCanBeDoneAgainAndASmallMovementIsNotOne() {
        val m = GestureSetup.Manual()
        m.pick("arm_right", t); quiet(m, 700)
        sweepY(m, 800, 250); quiet(m, 600)
        assertTrue(m.redo(t))
        assertEquals(0, m.count("arm_right")); assertEquals(1, m.redone)
        quiet(m, 700)
        sweepY(m, 500, 560, looks = 4)                  // a fidget: nothing went far enough
        quiet(m, 600)
        assertEquals(GestureSetup.Manual.Phase.SETTLE, m.phase)
        assertEquals(1, m.missed)
        // someone still moving is not armed: it waits for stillness
        sweepY(m, 300, 400, looks = 20)
        assertEquals(GestureSetup.Manual.Phase.SETTLE, m.phase)
        // a caught sweep nobody answers is not kept
        quiet(m, 700); sweepY(m, 800, 250); quiet(m, 600)
        assertEquals(GestureSetup.Manual.Phase.CAUGHT, m.phase)
        quiet(m, 21_000)
        assertEquals(0, m.count("arm_right")); assertEquals(2, m.redone)
    }

    @Test fun tenKeptMovesOnToTheNextGesture() {
        val m = GestureSetup.Manual()
        m.pick("arm_left", t)
        repeat(GestureSetup.TARGET) { quiet(m, 700); sweepY(m, 250, 800); quiet(m, 600); assertTrue(m.keep(t)) }
        assertEquals(10, m.count("arm_left"))
        assertEquals("arm_right", m.gesture?.id)
        assertEquals(GestureSetup.Manual.Phase.SETTLE, m.phase)
    }

    @Test fun theSweepIsTheFirstLongStrokeNotTheArmBeingLiftedOrComingBack() {
        fun s(dir: Int, travel: Int) = GestureSetup.Stroke('y', dir, travel, 400, 6, 30, 500)
        assertEquals(s(1, 520), GestureSetup.sweepOf(listOf(s(-1, 160), s(1, 520), s(-1, 500))))      // lift, sweep, back
        assertEquals(s(1, 400), GestureSetup.sweepOf(listOf(s(1, 400), s(-1, 520))))                 // the way back went further: still the first
        assertNull(GestureSetup.sweepOf(emptyList()))
    }

    private fun y(dir: Int, travel: Int = 500, ms: Int = 400) = GestureSetup.Capture(null, GestureSetup.Stroke('y', dir, travel, ms, 6, 30, 500))
    private fun x(dir: Int, travel: Int = 450, ms: Int = 350) = GestureSetup.Capture(GestureSetup.Stroke('x', dir, travel, ms, 6, 30, 500), null)

    @Test fun theFitLearnsFromKeptSweepsOnly() {
        // a camera turned 270, not mirrored: a sweep to the person's left runs up the camera's y axis
        val kept = mapOf("arm_left" to List(6) { y(1) } + y(-1), "arm_right" to List(6) { y(-1, travel = 600, ms = 500) })
        val f = GestureSetup.fitManual(kept, 270, false, emptyList())
        assertTrue(f.ok)
        assertEquals(270, f.rot); assertFalse(f.mirrored)
        assertEquals(7, f.keptCount["arm_left"]); assertEquals(6, f.used["arm_left"])        // the one that went the other way is a slip
        assertEquals(300, f.armTravel)                                                       // 60 % of the 20th percentile (500)
        assertEquals(750, f.armMs)                                                           // 1.5 x the 90th percentile (500 ms)
        assertNull(f.handTravel); assertNull(f.upTravel)
        assertEquals(12, f.pool.size)
        // too few kept: nothing changes
        val few = GestureSetup.fitManual(mapOf("arm_left" to List(5) { y(1) }, "arm_right" to List(6) { y(-1) }), 270, false, emptyList())
        assertFalse(few.ok); assertEquals(270, few.rot); assertTrue(few.problem!!.contains("5"))
        // every sweep the other way round: the picture is mirrored
        val flipped = GestureSetup.fitManual(mapOf("arm_left" to List(6) { y(-1) }, "arm_right" to List(6) { y(1) }), 270, false, emptyList())
        assertTrue(flipped.ok && flipped.mirrored)
    }

    @Test fun sweepsUpAndDownSetTheirOwnNumbersAndTheCameraTurn() {
        val arms = mapOf("arm_left" to List(6) { y(1) }, "arm_right" to List(6) { y(-1) })
        // turned 270: up the picture is the camera's x rising
        val f = GestureSetup.fitManual(arms + mapOf("up" to List(6) { x(1) }, "down" to List(6) { x(-1, travel = 400) }), 270, false, emptyList())
        assertTrue(f.ok); assertEquals(270, f.rot)
        assertEquals(240, f.upTravel)                                                        // 60 % of 400
        assertEquals(525, f.upMs)
        assertEquals(6, f.used["up"]); assertEquals(6, f.used["down"])
        assertEquals(12, f.pool.count { it.kind == "up" })
        // "up" went down the camera's x: the camera is turned the other way of the two (90)
        val other = GestureSetup.fitManual(arms + mapOf("up" to List(6) { x(-1) }, "down" to List(6) { x(1) }), 270, false, emptyList())
        assertEquals(90, other.rot)
        // the pool keeps up-and-down sweeps as their own kind
        val pool = GestureSetup.decode(GestureSetup.encode(f.pool))
        assertEquals(f.pool, pool)
        assertEquals(-1, GestureSetup.verticalDir(1, 270)); assertEquals(1, GestureSetup.verticalDir(1, 90))
    }

    @Test fun thePersonIsToldWhereToStandAndAreasComeFromWhereTheyStood() {
        fun at(centre: Int, wide: Int, head: Int = 200) = PoseLogic.Shoulders(wide, centre, head)
        assertEquals(PoseLogic.Place.NOT_SEEN, PoseLogic.place(null))
        assertEquals(PoseLogic.Place.GOOD, PoseLogic.place(at(500, 400)))
        assertEquals(PoseLogic.Place.STEP_BACK, PoseLogic.place(at(500, 700)))             // the shoulders fill the view
        assertEquals(PoseLogic.Place.STEP_BACK, PoseLogic.place(at(500, 400, head = 5)))   // the head is cut off at the top
        assertEquals(PoseLogic.Place.STEP_CLOSER, PoseLogic.place(at(500, 90)))
        assertEquals(PoseLogic.Place.TOWARDS_PICTURE_RIGHT, PoseLogic.place(at(300, 400)))
        assertEquals(PoseLogic.Place.TOWARDS_PICTURE_LEFT, PoseLogic.place(at(700, 400)))
        // the swipe area from its two side edges (either order): a sweep may begin a shoulder width past them
        val (begin, stand) = PoseLogic.swipeArea(at(650, 300), at(350, 280))
        assertEquals(50..950, begin)
        assertEquals(290..710, stand)
        // the back of the swipe area: shoulders a tenth narrower still count
        assertEquals(180, PoseLogic.farShoulders(at(500, 200)))
        // presence: what lies beyond the outer shoulder at each side is left out, at most 45 per cent
        assertEquals(10 to 15, PoseLogic.presenceMargins(at(200, 200), at(750, 200)))
        assertEquals(0 to 0, PoseLogic.presenceMargins(at(60, 200), at(950, 200)))
        assertEquals(45 to 0, PoseLogic.presenceMargins(at(900, 100), at(950, 100)))
        // marked sides replace the middle band
        fun swipe(s: SwipeLogic.Swipes) = (0 until 8).map { i -> val p = 120 + 500 * i / 7; s.update(i * 67L, 30, p, p - 15, p + 15, false, 900) }.filter { it != 0 } +
            (1..6).map { s.update(469L + it * 67, 0, -1, -1, -1, false, 900) }.filter { it != 0 }
        assertEquals(emptyList<Int>(), swipe(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 50))))                       // begins at 12 %: outside the middle half
        assertEquals(listOf(1), swipe(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(band = 50, bandLo = 60, bandHi = 950))))  // but inside what was marked
    }

    @Test fun aHandRaisedToTheHeadIsSeen() {
        fun person(wristV: Float, wristScore: Float = 0.6f, nose: Boolean = true): PoseLogic.Pose {
            val u = FloatArray(17); val v = FloatArray(17); val s = FloatArray(17)
            u[PoseLogic.L_SHOULDER] = 80f; u[PoseLogic.R_SHOULDER] = 160f; v[PoseLogic.L_SHOULDER] = 120f; v[PoseLogic.R_SHOULDER] = 120f
            s[PoseLogic.L_SHOULDER] = 0.8f; s[PoseLogic.R_SHOULDER] = 0.8f
            v[PoseLogic.NOSE] = 70f; s[PoseLogic.NOSE] = if (nose) 0.8f else 0f
            v[PoseLogic.R_WRIST] = wristV; s[PoseLogic.R_WRIST] = wristScore
            v[PoseLogic.L_WRIST] = 220f; s[PoseLogic.L_WRIST] = 0.6f
            return PoseLogic.Pose(u, v, s, 240, 320)
        }
        assertTrue(PoseLogic.handOnHead(person(60f)))                    // above the nose
        assertFalse(PoseLogic.handOnHead(person(110f)))                  // at the shoulder: a sweep's height, not the head
        assertFalse(PoseLogic.handOnHead(person(60f, wristScore = 0.1f)))   // a wrist the model is not sure of
        assertTrue(PoseLogic.handOnHead(person(30f, nose = false)))      // no nose found: a shoulder width above the shoulders
        assertFalse(PoseLogic.handOnHead(person(60f, nose = false)))
        assertFalse(PoseLogic.handOnHead(null))
    }
}
