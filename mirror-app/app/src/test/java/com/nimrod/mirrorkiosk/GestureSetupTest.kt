package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gesture setup: recording strokes, the step script, and fitting the swipe detector to one mirror. Numbers only throughout. */
class GestureSetupTest {
    private val step = 67L      // about 15 looks a second, the mirror's camera rate

    /** Looks of one stroke along the camera's y axis from [from] to [to] (0..1000), x staying put; the hand's spread is +-60. */
    private fun yStroke(t0: Long, from: Int, to: Int, looks: Int, changed: Int = 30, x: Int = 450): List<Pair<Long, GestureSetup.Axes>> =
        (0 until looks).map { i ->
            val y = from + (to - from) * i / (looks - 1)
            t0 + i * step to GestureSetup.Axes(changed, x, x - 80, x + 80, y, y - 60, y + 60)
        }

    private fun xStroke(t0: Long, from: Int, to: Int, looks: Int, changed: Int = 30, y: Int = 450): List<Pair<Long, GestureSetup.Axes>> =
        (0 until looks).map { i ->
            val x = from + (to - from) * i / (looks - 1)
            t0 + i * step to GestureSetup.Axes(changed, x, x - 60, x + 60, y, y - 80, y + 80)
        }

    private val quiet = GestureSetup.Axes(0, -1, -1, -1, -1, -1, -1)

    /** Run a session: [sweeps] makes the looks for one gesture step (given its start time and direction), the rest is quiet. */
    private fun run(sweeps: (step: GestureSetup.Step, t0: Long) -> List<Pair<Long, GestureSetup.Axes>>): GestureSetup.Session {
        val s = GestureSetup.Session(0)
        var t = 0L
        val fed = mutableSetOf<String>()
        while (!s.done && t < 10 * 60_000L) {
            val st = s.step
            if (st.kind != null && fed.add(st.id)) {
                val looks = sweeps(st, t)
                for ((ms, a) in looks) { if (s.done || s.step !== st) break; s.look(ms, a); t = ms }
                t += 100
                continue
            }
            s.look(t, quiet); s.tick(t)
            t += 100
        }
        return s
    }

    /** Ten sweeps the prompted way along y, each followed by a slower arm coming back, then a pause. [sign] is the camera's
     *  direction for a sweep towards the person's left (rot 270, not mirrored: +1). */
    private fun armSweeps(sign: Int, n: Int = 10, travelFrom: Int = 250, travelTo: Int = 750): (GestureSetup.Step, Long) -> List<Pair<Long, GestureSetup.Axes>> =
        { st, t0 ->
            if (st.kind != "arm") emptyList() else {
                val out = mutableListOf<Pair<Long, GestureSetup.Axes>>()
                var t = t0 + 500
                val d = if (st.dir < 0) sign else -sign
                val (a, b) = if (d > 0) travelFrom to travelTo else travelTo to travelFrom
                repeat(n) {
                    out += yStroke(t, a, b, 7); t += 7 * step + 150
                    out += yStroke(t, b, a, 12); t += 12 * step + 700          // the arm coming back, slower
                }
                out
            }
        }

    @Test fun aRecorderKeepsAStrokeAndDropsAWiggle() {
        val r = GestureSetup.Recorder('y')
        val seen = (yStroke(0, 200, 750, 8) + (1000L to quiet)).mapNotNull { (ms, a) -> r.feed(ms, a.changed, a.y, a.yLo, a.yHi, a.x) }
        assertEquals(1, seen.size)
        assertEquals(1, seen[0].dir)
        assertTrue(seen[0].travel in 450..650)
        assertEquals(7 * 67, seen[0].ms)
        val wiggle = (yStroke(2000, 500, 560, 6) + (3000L to quiet)).mapNotNull { (ms, a) -> r.feed(ms, a.changed, a.y, a.yLo, a.yHi, a.x) }
        assertEquals(emptyList<GestureSetup.Stroke>(), wiggle)
    }

    @Test fun aStrokeThatTurnsRoundIsTwoStrokes() {
        val r = GestureSetup.Recorder('y')
        val looks = yStroke(0, 200, 750, 8) + yStroke(8 * 67, 750, 200, 8) + (3000L to quiet)
        val seen = looks.mapNotNull { (ms, a) -> r.feed(ms, a.changed, a.y, a.yLo, a.yHi, a.x) }
        assertEquals(listOf(1, -1), seen.map { it.dir })
    }

    @Test fun theStepsAskForTenOfEach() {
        val gesture = GestureSetup.STEPS.filter { it.kind != null }
        assertEquals(listOf("arm_left", "arm_right", "hand_left", "hand_right"), gesture.map { it.id })
        assertTrue(gesture.all { it.target == 10 })
        assertEquals(listOf(-1, 1, -1, 1), gesture.map { it.dir })
    }

    @Test fun aFullSetupOnTheTestedMirrorKeepsItsTurnAndFitsTheThresholds() {
        val s = run(armSweeps(sign = 1))
        assertTrue(s.done)
        assertEquals(listOf("hand_left", "hand_right"), s.skipped)            // nobody flicked: both hand steps were skipped
        assertEquals(10, GestureSetup.countOf(s.strokes["arm_left"]!!))
        val f = GestureSetup.fit(s, rot = 270, mirrored = false, pool = emptyList())
        assertTrue(f.problem, f.ok)
        assertEquals(270, f.rot)
        assertFalse(f.mirrored)
        assertEquals(20, f.arms)
        assertEquals(20, f.caughtArm)
        assertEquals(20, f.newSamples.size)
        assertTrue(f.newSamples.all { it.kind == "arm" })
        assertEquals(10, f.newSamples.count { it.dir < 0 })
        // a sweep here travels about 540 and takes 0.4 to 0.6 s (the smoothed end trails the hand a little): travel 60 % of the
        // 20th percentile, time 1.5 x the 90th, inside the clamps and well under the built-in 1.5 s
        assertTrue("${f.armTravel}", f.armTravel!! in 280..360)
        assertTrue("${f.armMs}", f.armMs!! in 600..1000)
        assertNull(f.handTravel)                                              // not enough flicks: hands keep the defaults
    }

    @Test fun aMirroredPictureIsFoundFromTheSweeps() {
        val f = GestureSetup.fit(run(armSweeps(sign = -1)), rot = 270, mirrored = false, pool = emptyList())
        assertTrue(f.problem, f.ok)
        assertTrue(f.mirrored)
        assertEquals(20, f.caughtArm)
    }

    @Test fun sweepsAlongTheOtherAxisChangeTheTurn() {
        val s = run { st, t0 ->
            if (st.kind != "arm") emptyList() else {
                val out = mutableListOf<Pair<Long, GestureSetup.Axes>>()
                var t = t0 + 500
                repeat(10) {
                    val (a, b) = if (st.dir < 0) 250 to 750 else 750 to 250
                    out += xStroke(t, a, b, 7); t += 7 * step + 150
                    out += xStroke(t, b, a, 12); t += 12 * step + 700
                }
                out
            }
        }
        val f = GestureSetup.fit(s, rot = 270, mirrored = false, pool = emptyList())
        assertTrue(f.problem, f.ok)
        assertEquals(0, f.rot)
    }

    @Test fun tooFewSweepsChangeNothing() {
        val f = GestureSetup.fit(run(armSweeps(sign = 1, n = 3)), rot = 270, mirrored = false, pool = emptyList())
        assertFalse(f.ok)
        assertNotNull(f.problem)
        assertEquals(270, f.rot)
        assertNull(f.armTravel)
        assertEquals(0, f.newSamples.size)
    }

    @Test fun everySetupAddsToThePool() {
        val first = GestureSetup.fit(run(armSweeps(sign = 1)), 270, false, emptyList())
        val second = GestureSetup.fit(run(armSweeps(sign = 1, travelFrom = 300, travelTo = 650)), 270, false, first.pool)
        assertEquals(40, second.pool.size)
        // the shorter second person's sweeps pull the travel needed down
        assertTrue("${first.armTravel} -> ${second.armTravel}", second.armTravel!! < first.armTravel!!)
        val big = List(500) { GestureSetup.Sample("arm", if (it % 2 == 0) 1 else -1, 500, 400, 7, 30, 450) }
        assertEquals(GestureSetup.POOL_MAX, GestureSetup.fit(run(armSweeps(sign = 1)), 270, false, big).pool.size)
    }

    @Test fun thePoolIsKeptAsNumbersAndReadBack() {
        val pool = listOf(GestureSetup.Sample("arm", -1, 520, 430, 7, 40, 500), GestureSetup.Sample("hand", 1, 210, 380, 5, 6, 320))
        val text = GestureSetup.encode(pool)
        assertEquals("a,-1,520,430,7,40,500;h,1,210,380,5,6,320", text)
        assertEquals(pool, GestureSetup.decode(text))
        assertEquals(pool, GestureSetup.decode(text + ";x,1,2,3,4,5,6;a,0,1,2,3,4,5;garbage"))
        assertEquals(emptyList<GestureSetup.Sample>(), GestureSetup.decode(null))
    }

    @Test fun percentilesAndTurns() {
        assertEquals(20, GestureSetup.percentile((1..100).toList(), 20).let { if (it in 20..21) 20 else it })
        assertEquals(0, GestureSetup.percentile(emptyList(), 50))
        assertEquals('y', GestureSetup.axisOf(270)); assertEquals('x', GestureSetup.axisOf(180))
        assertEquals(-1, GestureSetup.sidewaysDir(1, 90)); assertEquals(1, GestureSetup.sidewaysDir(1, 270))
    }

    @Test fun theFittedNumbersReachTheDetector() {
        // a short sweep (travel about 300) misses with the built-in 350 but counts once setup fitted 250
        fun sweep(sw: SwipeLogic.Swipes): List<Int> {
            (0 until 15).forEach { i -> sw.update(i * 67L, 1, 500, 500, 500, false, 400) }
            return (0 until 7).map { i -> val p = 350 + 300 * i / 6; sw.update(2000L + i * 67, 30, p, p - 10, p + 10, false, 400) }.filter { it != 0 } +
                (1..6).map { sw.update(2402L + it * 67, 0, -1, -1, -1, false, 400) }.filter { it != 0 }      // the hand stops: answered now
        }
        assertEquals(emptyList<Int>(), sweep(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(hands = false))))
        assertEquals(listOf(1), sweep(SwipeLogic.Swipes(tuning = SwipeLogic.Tuning(hands = false, armTravel = 250))))
    }
}
