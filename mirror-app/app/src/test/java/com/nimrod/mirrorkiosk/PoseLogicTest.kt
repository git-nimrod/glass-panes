package com.nimrod.mirrorkiosk

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gesture research (test builds): turning frames upright, the camera check, pairing a hand and moving the cursor. */
class PoseLogicTest {
    private val w = 320
    private val h = 240

    /** A pose with only the shoulders set, in a 240 x 320 upright picture: [l] and [r] are their places across it (pixels). */
    private fun person(l: Float, r: Float, score: Float = 0.8f): PoseLogic.Pose {
        val u = FloatArray(17); val v = FloatArray(17); val s = FloatArray(17)
        u[PoseLogic.L_SHOULDER] = l; u[PoseLogic.R_SHOULDER] = r; s[PoseLogic.L_SHOULDER] = score; s[PoseLogic.R_SHOULDER] = score
        return PoseLogic.Pose(u, v, s, 240, 320)
    }

    @Test fun theSwipePoseCheckWantsSomeoneStandingCloseAndInTheMiddle() {
        // gesture setup measured shoulders 400 thousandths of the picture wide: 240 or more still counts (up to 1.67 times as far away)
        val need = PoseLogic.minShoulders(400)
        assertEquals(240, need)
        assertEquals(PoseLogic.DEFAULT_SHOULDERS_PM, PoseLogic.minShoulders(0))          // never measured: the built-in estimate
        // standing where they were measured, in the middle
        val here = PoseLogic.shoulders(person(72f, 168f))
        assertEquals(PoseLogic.Shoulders(400, 500), here)
        assertEquals(PoseLogic.Standing.OK, PoseLogic.standing(here, need, 100, 900))
        // across the room: the same person, a third as wide
        assertEquals(PoseLogic.Standing.TOO_FAR, PoseLogic.standing(PoseLogic.shoulders(person(104f, 136f)), need, 100, 900))
        // walking past close by, side-on: the shoulders nearly line up, so they are narrow however near
        assertEquals(PoseLogic.Standing.TOO_FAR, PoseLogic.standing(PoseLogic.shoulders(person(118f, 130f)), need, 100, 900))
        // close, but at the edge of the picture: outside the gesture zone
        assertEquals(PoseLogic.Standing.OFF_CENTRE, PoseLogic.standing(PoseLogic.shoulders(person(0f, 30f)), 100, 100, 900))
        assertEquals(PoseLogic.Standing.OFF_CENTRE, PoseLogic.standing(PoseLogic.Shoulders(300, 950), need, 100, 900))
        // nobody the model is sure of: an unsure pair of shoulders is no person
        assertEquals(null, PoseLogic.shoulders(person(72f, 168f, score = 0.2f)))
        assertEquals(PoseLogic.Standing.NO_PERSON, PoseLogic.standing(null, need, 100, 900))
        // what setup keeps of its looks while the person stands still
        assertEquals(400, PoseLogic.median(listOf(380, 400, 410, 395, 520)))
        assertEquals(null, PoseLogic.median(emptyList()))
    }

    @Test fun everyRotationVisitsEveryCameraPixelOnce() {
        for (rot in intArrayOf(0, 90, 180, 270)) {
            val (uw, uh) = PoseLogic.upright(w, h, rot)
            val seen = HashSet<Int>()
            for (v in 0 until uh) for (u in 0 until uw) {
                val (x, y) = PoseLogic.toCamera(u, v, w, h, rot)
                assertTrue("rot $rot: $x,$y", x in 0 until w && y in 0 until h)
                seen.add(y * w + x)
            }
            assertEquals("rot $rot", w * h, seen.size)
        }
    }

    @Test fun ninetyDegreesPutsTheCameraLeftEdgeAtTheTop() {
        // turned 90 clockwise: the camera's left column (x = 0) becomes the upright picture's top row
        val (x, y) = PoseLogic.toCamera(100, 0, w, h, 90)
        assertEquals(0, x)
        assertEquals(h - 1 - 100, y)
    }

    @Test fun sampleTurnsUprightAndPadsWithBlack() {
        // a frame that is bright only in its left column strip (x < 40), grey colour (U = V = 128)
        val nv21 = ByteArray(w * h * 3 / 2) { 128.toByte() }
        for (y in 0 until h) for (x in 0 until w) nv21[y * w + x] = (if (x < 40) 235 else 16).toByte()
        val out = ByteArray(PoseLogic.SIZE * PoseLogic.SIZE * 3)
        PoseLogic.sample(nv21, w, h, 90, out)
        fun px(i: Int, j: Int) = out[(j * PoseLogic.SIZE + i) * 3].toInt() and 0xff
        // upright 240 x 320 inside a 320 square: 40 px of black padding each side (24 of 192 model pixels)
        assertEquals(0, px(5, 96))
        assertEquals(0, px(186, 96))
        // the camera's left strip is now along the top
        assertTrue(px(96, 5) > 200)
        assertTrue(px(96, 150) < 30)
    }

    /** A standing person in an upright 240 x 320 picture; [raise] = which wrist is up (-1 none), [mirrorPic] = picture is mirrored. */
    private fun person(raise: Int = -1, wristDx: Float = 0f, wristDy: Float = 0f, score: Float = 0.8f): PoseLogic.Pose {
        val u = FloatArray(17) { 120f }; val v = FloatArray(17) { 160f }; val s = FloatArray(17) { score }
        v[PoseLogic.NOSE] = 80f
        // a normal camera: the person's LEFT shoulder is on the picture's RIGHT
        u[PoseLogic.L_SHOULDER] = 150f; u[PoseLogic.R_SHOULDER] = 90f; v[PoseLogic.L_SHOULDER] = 120f; v[PoseLogic.R_SHOULDER] = 120f
        u[PoseLogic.L_HIP] = 140f; u[PoseLogic.R_HIP] = 100f; v[PoseLogic.L_HIP] = 220f; v[PoseLogic.R_HIP] = 220f
        u[PoseLogic.L_WRIST] = 160f; u[PoseLogic.R_WRIST] = 80f; v[PoseLogic.L_WRIST] = 230f; v[PoseLogic.R_WRIST] = 230f
        if (raise >= 0) { u[raise] = (if (raise == PoseLogic.L_WRIST) 165f else 75f) + wristDx; v[raise] = 40f + wristDy }
        return PoseLogic.Pose(u, v, s, 240, 320)
    }

    @Test fun anUprightPersonScoresHigherThanAnUpsideDownOne() {
        val up = person()
        val flipped = PoseLogic.Pose(up.u, FloatArray(17) { 320f - up.v[it] }, up.score, 240, 320)
        assertTrue(PoseLogic.uprightScore(up) > PoseLogic.uprightScore(flipped))
    }

    @Test fun theRaisedHandIsFoundAndItsSide() {
        assertEquals(-1, PoseLogic.raisedWrist(person()))
        assertEquals(PoseLogic.R_WRIST, PoseLogic.raisedWrist(person(PoseLogic.R_WRIST)))
        // normal camera: the right hand shows on the picture's left
        assertEquals(-1, PoseLogic.raisedSide(person(PoseLogic.R_WRIST)))
        assertEquals(1, PoseLogic.raisedSide(person(PoseLogic.L_WRIST)))
        // a weak wrist does not count
        val p = person(PoseLogic.R_WRIST); p.score[PoseLogic.R_WRIST] = 0.1f
        assertEquals(-1, PoseLogic.raisedWrist(p))
    }

    @Test fun holdingAHandUpPairsAfterTheHoldTime() {
        val t = PoseLogic.Tracker(mirrored = false)
        t.update(person(PoseLogic.R_WRIST), 0)
        assertEquals(PoseLogic.Tracker.State.PAIRING, t.state)
        t.update(person(PoseLogic.R_WRIST), 400)
        assertEquals(PoseLogic.Tracker.State.PAIRING, t.state)
        t.update(person(PoseLogic.R_WRIST), 750)
        assertEquals(PoseLogic.Tracker.State.PAIRED, t.state)
        assertEquals(1, t.pairs)
        // lowering the hand before the hold time resets it
        val t2 = PoseLogic.Tracker(mirrored = false)
        t2.update(person(PoseLogic.R_WRIST), 0); t2.update(person(), 300); t2.update(person(PoseLogic.R_WRIST), 600)
        assertEquals(PoseLogic.Tracker.State.PAIRING, t2.state)
    }

    @Test fun theCursorFollowsTheHandTheWayTheMirrorShowsIt() {
        for (mirrored in listOf(false, true)) {
            val t = PoseLogic.Tracker(mirrored)
            t.update(person(PoseLogic.R_WRIST), 0); t.update(person(PoseLogic.R_WRIST), 800)
            // the person moves their hand to THEIR right: on a normal camera that is the picture's left (u falls)
            val toTheirRight = if (mirrored) 60f else -60f
            var ms = 800L
            repeat(12) { ms += 120; t.update(person(PoseLogic.R_WRIST, wristDx = toTheirRight, wristDy = 120f), ms) }
            assertTrue("mirrored=$mirrored sx=${t.sx}", t.sx > 0.7)      // the cursor goes to their right on the screen
            assertTrue("mirrored=$mirrored sy=${t.sy}", t.sy > 0.6)      // and down
        }
    }

    @Test fun losingTheHandUnpairsAfterAWhile() {
        val t = PoseLogic.Tracker(mirrored = false)
        t.update(person(PoseLogic.R_WRIST), 0); t.update(person(PoseLogic.R_WRIST), 800)
        t.update(null, 1500)
        assertEquals(PoseLogic.Tracker.State.PAIRED, t.state)
        t.update(null, 6000)
        assertEquals(PoseLogic.Tracker.State.PAIRED, t.state)                // it holds on for several seconds
        t.update(null, 6900)
        assertEquals(PoseLogic.Tracker.State.WAITING, t.state)
        assertEquals(1, t.losses)
    }

    /** The same person with the [wrist] arm held straight out to the side (level with the shoulder, well past it). */
    private fun armOut(wrist: Int, mirrorPic: Boolean = false): PoseLogic.Pose {
        val p = person()
        if (mirrorPic) for (k in 0 until 17) p.u[k] = 240f - p.u[k]
        val sh = if (wrist == PoseLogic.L_WRIST) PoseLogic.L_SHOULDER else PoseLogic.R_SHOULDER
        val mid = (p.u[PoseLogic.L_SHOULDER] + p.u[PoseLogic.R_SHOULDER]) / 2
        val dir = if (p.u[sh] >= mid) 1f else -1f
        p.u[wrist] = p.u[sh] + dir * 95f; p.v[wrist] = p.v[sh] + 5f        // shoulders are 60 apart: 1.6 widths out
        return p
    }

    @Test fun anArmStraightOutToTheSidePairsToo() {
        for (mirrorPic in listOf(false, true)) for (wr in intArrayOf(PoseLogic.L_WRIST, PoseLogic.R_WRIST)) {
            val p = armOut(wr, mirrorPic)
            assertEquals("mirror=$mirrorPic wrist=$wr", wr, PoseLogic.outWrist(p))
            assertEquals(wr to 2, PoseLogic.pairingWrist(p))
        }
        // arms down, or an arm out but bent down by the hip, does not count
        assertEquals(-1, PoseLogic.outWrist(person()))
        val low = armOut(PoseLogic.R_WRIST); low.v[PoseLogic.R_WRIST] += 60f
        assertEquals(-1, PoseLogic.outWrist(low))
        // a hand only a little way out from the shoulder does not count
        val near = armOut(PoseLogic.R_WRIST); near.u[PoseLogic.R_WRIST] = near.u[PoseLogic.R_SHOULDER] - 30f
        assertEquals(-1, PoseLogic.outWrist(near))
        // a raised hand is still found first, as "raised"
        assertEquals(PoseLogic.R_WRIST to 1, PoseLogic.pairingWrist(person(PoseLogic.R_WRIST)))
        // and the tracker pairs on an arm held out
        val t = PoseLogic.Tracker(mirrored = false)
        t.update(armOut(PoseLogic.L_WRIST), 0); t.update(armOut(PoseLogic.L_WRIST), 750)
        assertEquals(PoseLogic.Tracker.State.PAIRED, t.state)
        assertEquals(2, t.kind)
    }

    @Test fun aCropReadsTheRightPartAndMapsPointsBack() {
        // a frame bright only in one block of the upright picture (rot 0: camera = upright), the crop centred on it
        val nv21 = ByteArray(w * h * 3 / 2) { 128.toByte() }
        for (y in 0 until h) for (x in 0 until w) nv21[y * w + x] = (if (x in 100 until 140 && y in 60 until 100) 235 else 16).toByte()
        val crop = PoseLogic.Crop(80f, 40f, 80f)
        val out = ByteArray(PoseLogic.SIZE * PoseLogic.SIZE * 3)
        PoseLogic.sample(nv21, w, h, 0, out, crop)
        fun px(i: Int, j: Int) = out[(j * PoseLogic.SIZE + i) * 3].toInt() and 0xff
        assertTrue(px(96, 96) > 200)          // the middle of the crop is the bright block
        assertTrue(px(5, 5) < 30)             // its corner is not
        // a point the model puts in the middle of the square comes back in the middle of the crop
        val raw = FloatArray(51) { 0.5f }
        val p = PoseLogic.pose(raw, w, h, 0, crop)
        assertEquals(120f, p.u[0], 0.01f); assertEquals(80f, p.v[0], 0.01f)
        // with no crop it is the whole picture, as before
        val q = PoseLogic.pose(raw, w, h, 0)
        assertEquals(160f, q.u[0], 0.01f); assertEquals(120f, q.v[0], 0.01f)
        // a crop reaching past the picture reads black there
        PoseLogic.sample(nv21, w, h, 0, out, PoseLogic.Crop(-200f, -200f, 100f))
        assertEquals(0, px(96, 96))
    }

    @Test fun theZoomFollowsThePersonAndLetsGoWhenTheyAreLost() {
        // a small person far away in a 480 x 640 upright picture: shoulders 40 px apart
        val u = FloatArray(17) { 240f }; val v = FloatArray(17) { 300f }; val sc = FloatArray(17) { 0.8f }
        u[PoseLogic.L_SHOULDER] = 260f; u[PoseLogic.R_SHOULDER] = 220f; v[PoseLogic.L_SHOULDER] = 280f; v[PoseLogic.R_SHOULDER] = 280f
        val far = PoseLogic.Pose(u, v, sc, 480, 640)
        val c = PoseLogic.nextCrop(far, null)!!
        assertEquals(248f, c.side, 0.5f)                                   // six shoulder widths (and some), much less than 640
        assertEquals(240f, c.left + c.side / 2, 0.5f)                      // centred on the shoulders
        assertTrue(c.top + c.side / 2 > 280f)                              // a little below them
        // eased half way from the last one
        val moved = PoseLogic.nextCrop(far, PoseLogic.Crop(0f, 0f, 400f))!!
        assertEquals((400f + c.side) / 2, moved.side, 0.5f)
        // nobody, or no shoulders: back to the whole picture
        assertEquals(null, PoseLogic.nextCrop(null, c))
        val noShoulders = PoseLogic.Pose(u, v, FloatArray(17) { 0.1f }, 480, 640)
        assertEquals(null, PoseLogic.nextCrop(noShoulders, c))
        // someone close up: the square would be the whole picture anyway
        u[PoseLogic.L_SHOULDER] = 400f; u[PoseLogic.R_SHOULDER] = 80f
        assertEquals(null, PoseLogic.nextCrop(PoseLogic.Pose(u, v, sc, 480, 640), null))
    }

    @Test fun theLineSaysWhatTheCameraFinds() {
        assertEquals("No picture from the camera", PoseLogic.seen(null))
        assertEquals("I can't see anyone", PoseLogic.seen(PoseLogic.Pose(FloatArray(17), FloatArray(17), FloatArray(17), 240, 320)))
        val p = person(PoseLogic.R_WRIST); p.score[PoseLogic.L_WRIST] = 0.1f
        assertEquals("Head ✓   Shoulders ✓   Left hand ✗   Right hand ✓", PoseLogic.seen(p))
        assertEquals(1.33f, PoseLogic.wristUp(p, PoseLogic.R_WRIST)!!, 0.01f)       // 80 px above the shoulders, which are 60 apart
        assertEquals(null, PoseLogic.wristUp(p, PoseLogic.L_WRIST))
        assertEquals(0.25f, PoseLogic.shoulderShare(p), 0.001f)
    }

    /** A paired tracker (right hand raised) at 800 ms. */
    private fun paired(): PoseLogic.Tracker {
        val t = PoseLogic.Tracker(mirrored = false)
        t.update(person(PoseLogic.R_WRIST), 0); t.update(person(PoseLogic.R_WRIST), 800)
        assertEquals(PoseLogic.Tracker.State.PAIRED, t.state)
        return t
    }

    @Test fun aWeakReadingLeavesTheDotWhereItIs() {
        val t = paired()
        var ms = 800L
        repeat(6) { ms += 150; t.update(person(PoseLogic.R_WRIST, wristDx = -10f), ms) }    // settle a little to their right
        val x = t.sx; val y = t.sy
        val weak = person(PoseLogic.R_WRIST, wristDx = -50f, wristDy = 40f); weak.score[PoseLogic.R_WRIST] = 0.25f
        ms += 150; t.update(weak, ms)
        assertEquals(0, t.used)
        assertEquals(x, t.sx, 1e-9); assertEquals(y, t.sy, 1e-9)
        // weak readings for 6 s unpair it, as no reading at all does
        repeat(38) { ms += 150; t.update(weak, ms) }
        assertEquals(PoseLogic.Tracker.State.PAIRED, t.state)
        repeat(2) { ms += 150; t.update(weak, ms) }
        assertEquals(PoseLogic.Tracker.State.WAITING, t.state)
    }

    @Test fun aOneLookLeapIsIgnoredButALeapThatStaysIsFollowed() {
        val t = paired()
        var ms = 800L
        repeat(4) { ms += 150; t.update(person(PoseLogic.R_WRIST), ms) }
        val x = t.sx
        // one look far to their right, then back: the dot never goes there
        ms += 150; t.update(person(PoseLogic.R_WRIST, wristDx = -80f), ms)
        assertEquals(2, t.used); assertEquals(x, t.sx, 1e-9)
        ms += 150; t.update(person(PoseLogic.R_WRIST), ms)
        assertEquals(1, t.used); assertTrue(abs(t.sx - x) < 0.02)
        // the same leap twice in a row is real: the dot follows
        ms += 150; t.update(person(PoseLogic.R_WRIST, wristDx = -80f), ms)
        assertEquals(2, t.used)
        ms += 150; t.update(person(PoseLogic.R_WRIST, wristDx = -80f), ms)
        assertEquals(1, t.used); assertTrue("sx=${t.sx}", t.sx > x + 0.1)
    }

    @Test fun smallWobbleBarelyMovesTheDot() {
        // the wrist shaking 6 px either way (a tenth of a shoulder width) every look while the hand is still, in the middle of the
        // reach box (its centre is 0.5 widths out from the right shoulder at u 90: u 60)
        val t = paired()
        var ms = 800L; var lo = 1.0; var hi = 0.0
        repeat(40) { i -> ms += 150; t.update(person(PoseLogic.R_WRIST, wristDx = if (i % 2 == 0) -9f else -21f, wristDy = 74f), ms); if (i > 10) { lo = minOf(lo, t.sx); hi = maxOf(hi, t.sx) } }
        assertTrue("dot moved ${hi - lo}", hi - lo < 0.03)        // the raw readings swing about 0.05 of the screen
    }

    @Test fun theReachBoxIsSmallAndFasterAtTheEdges() {
        // shoulders 60 px apart at v 120; the right shoulder at u 90 (a normal camera: their right is the picture's left, so "out" is -1)
        fun at(u: Float, v: Float) = PoseLogic.reach(u, v, 90f, 120f, 60f, -1f, mirrored = false)
        // the middle of the box: 0.5 widths out from the shoulder (u 60), 0.1 widths above the shoulder line (v 114)
        assertEquals(0.5, at(60f, 114f).first, 1e-6); assertEquals(0.5, at(60f, 114f).second, 1e-6)
        // a hand 0.85 widths either way reaches the sides, one width up or down the top and bottom: hand moves, not arm sweeps
        assertEquals(1.0, at(60f - 51f, 114f).first, 1e-6)                  // out to their right
        assertEquals(0.0, at(60f + 51f, 114f).first, 1e-6)                  // across to their left
        assertEquals(0.0, at(60f, 54f).second, 1e-6)
        assertEquals(1.0, at(60f, 174f).second, 1e-6)
        // past the box the dot stays at the edge
        assertEquals(1.0, at(-200f, 400f).first, 1e-6); assertEquals(1.0, at(-200f, 400f).second, 1e-6)
        // gentle in the middle, quick at the edges: half way out moves the dot well under half way to the edge
        val half = at(60f - 25.5f, 114f).first - 0.5
        assertTrue("half=$half", half in 0.1..0.2)
        assertEquals(0.0, PoseLogic.edgeCurve(0f).toDouble(), 1e-6); assertEquals(1.0, PoseLogic.edgeCurve(1f).toDouble(), 1e-6)
        // a mirrored picture: their right is the picture's right
        assertEquals(1.0, PoseLogic.reach(240f, 114f, 150f, 120f, 60f, 1f, mirrored = true).first, 1e-6)
    }

    /** A person with both arms down, shoulders at [mid], and the [wrist] at u ([wu]) at chest height. */
    private fun sweep(wrist: Int, wu: Float, mid: Float = 120f): PoseLogic.Pose {
        val p = person()
        for (k in 0 until 17) p.u[k] += mid - 120f
        p.u[wrist] = wu; p.v[wrist] = 150f
        return p
    }

    @Test fun aQuickSidewaysSweepIsASwipe() {
        val s = PoseLogic.Swipe(mirrored = false)
        // the right hand sweeps from u 160 to u 60 (100 px, 1.7 shoulder widths) in 450 ms: on a normal camera that is to their right
        assertEquals(0, s.update(sweep(PoseLogic.R_WRIST, 160f), 0))
        assertEquals(0, s.update(sweep(PoseLogic.R_WRIST, 120f), 150))
        assertEquals(0, s.update(sweep(PoseLogic.R_WRIST, 90f), 300))
        assertEquals(1, s.update(sweep(PoseLogic.R_WRIST, 60f), 450))
        // then quiet for a moment, even if it sweeps back at once
        assertEquals(0, s.update(sweep(PoseLogic.R_WRIST, 160f), 700))
        // back the other way after the quiet time: to their left
        assertEquals(0, s.update(sweep(PoseLogic.R_WRIST, 60f), 2000))
        assertEquals(-1, s.update(sweep(PoseLogic.R_WRIST, 160f), 2300))
        assertEquals(2, s.swipes)
    }

    @Test fun slowMovesAndWalkingPastAreNotSwipes() {
        val s = PoseLogic.Swipe(mirrored = false)
        // the same 100 px, but over 1.2 s
        var ms = 0L
        for (u in listOf(160f, 140f, 120f, 100f, 80f, 60f)) { assertEquals(0, s.update(sweep(PoseLogic.R_WRIST, u), ms)); ms += 240 }
        // walking past: the shoulders move with the hand
        val w = PoseLogic.Swipe(mirrored = false)
        ms = 0
        for (d in listOf(0f, 40f, 80f, 120f)) { assertEquals(0, w.update(sweep(PoseLogic.R_WRIST, 160f - d, mid = 120f - d), ms)); ms += 150 }
        // a hand up over the head does not count (that is pairing), nor is a mirrored picture's direction wrong
        val m = PoseLogic.Swipe(mirrored = true)
        m.update(sweep(PoseLogic.R_WRIST, 60f), 0)
        assertEquals(1, m.update(sweep(PoseLogic.R_WRIST, 160f), 300))      // mirrored: picture right = their right
    }

    @Test fun afterASwipeTheDotHoldsThenFollowsFromWhereTheHandIs() {
        val t = paired()
        var ms = 800L
        repeat(3) { ms += 150; t.update(person(PoseLogic.R_WRIST), ms) }
        val x = t.sx
        t.hold(ms + 800)
        ms += 150; t.update(person(PoseLogic.R_WRIST, wristDx = -40f), ms)
        assertEquals(x, t.sx, 1e-9)                                           // held
        ms += 1000; t.update(person(PoseLogic.R_WRIST, wristDx = -40f), ms)
        assertEquals(1, t.used)                                               // no leap check after a hold: it follows at once
        assertTrue(t.sx > x)
    }

    @Test fun pairingWithTheHandUpStartsAtTheTopAndCanReachTheBottom() {
        val t = paired()                                       // right hand raised to v 40, 80 px over the shoulders
        assertTrue("sy=${t.sy}", t.sy < 0.2)
        var ms = 800L
        repeat(12) { ms += 150; t.update(person(PoseLogic.R_WRIST, wristDy = 170f), ms) }     // lowered to the waist
        assertTrue("sy=${t.sy}", t.sy > 0.95)
    }

    @Test fun theFilterSettlesOnASteadyValue() {
        val f = PoseLogic.OneEuro()
        var out = 0.0
        f.filter(0.0, 0)
        for (i in 1..40) out = f.filter(1.0, i * 120L)
        assertEquals(1.0, out, 0.01)
    }
}
