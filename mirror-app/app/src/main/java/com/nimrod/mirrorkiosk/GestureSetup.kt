package com.nimrod.mirrorkiosk

import kotlin.math.abs

/**
 * Gesture setup, led by the mirror's own screen (owner, Nov 30, 2026: "the screen leads it, not the computer"). Home Assistant only
 * presses start (GET /gesture/setup?start=1); the mirror then asks the person to stand still, sweep their arm towards their left ten
 * times and towards their right ten times, and flick a hand ten times each way (the hand steps end early when no flick comes), and
 * fits the swipe detector to what it saw. Pure, so it is unit-tested; GestureSetupScreen.kt runs it on the mirror.
 *
 * Numbers only, like everything the camera does here: each stroke becomes [Sample] (kind, direction, travel, time, looks, peak
 * squares, height). No picture is kept or sent. Every setup ADDS its samples to the mirror's pool (up to [POOL_MAX]), so a second
 * session, or another person in the house, makes the fit better rather than replacing it.
 *
 * What it works out:
 * - which camera axis is sideways for the person, so the camera turn ([SwipeLogic.ROTATIONS]): the current turn is kept when its
 *   axis matches, otherwise the other family's usual turn (270 for the y axis, 0 for the x axis);
 * - whether the picture is mirrored: each step's first stroke is the sweep (the arm then comes back the other way), and the sweep
 *   is usually the quicker of the two directions; those votes decide;
 * - how far and how fast a sweep must be on this mirror, from the pool: travel 60 % of the 20th percentile, time 1.5 x the 90th
 *   percentile, each clamped ([fit]).
 */
object GestureSetup {
    /** At least this many sweeps each way (arms) before a setup changes anything. */
    const val MIN_PER_DIR = 6
    /** Samples kept on the mirror, newest last. */
    const val POOL_MAX = 400

    // ---------------------------------------------------------------- strokes

    /** One stroke as the camera saw it along one of its own axes ('x' or 'y'), before we know which way the person faces. */
    data class Stroke(val axis: Char, val dir: Int, val travel: Int, val ms: Int, val looks: Int, val peak: Int, val up: Int)

    /** One sweep the person made, as it is kept on the mirror: [kind] "arm" or "hand", [dir] -1 = towards their left, +1 = right. */
    data class Sample(val kind: String, val dir: Int, val travel: Int, val ms: Int, val looks: Int, val peak: Int, val up: Int)

    /**
     * Records strokes along one axis, more leniently than [SwipeLogic.Detector] (it must also see the sweeps the detector would miss,
     * or the fit could never loosen it). A stroke ends after [gapMs] with no usable look, or when it turns round by [turnBack]; it is
     * kept when it went at least [minTravel] (of 1000) over at least [minLooks] looks within [maxMs]. Travel is measured the
     * detector's way: the further of the smoothed centre and the leading edge.
     */
    class Recorder(
        val axis: Char, val minChanged: Int = 5, val hardMax: Int = 320, val minTravel: Int = 150, val minLooks: Int = 3,
        val maxMs: Long = 3000, val gapMs: Long = 350, val turnBack: Int = 80,
    ) {
        private var active = false
        private var startMs = 0L; private var lastMs = 0L; private var farMs = 0L; private var looks = 0
        private var startPos = 0.0; private var pos = 0.0; private var far = 0.0
        private var startLo = 0; private var startHi = 0; private var lead = 0
        private var dir = 0; private var peak = 0; private var upSum = 0L; private var upN = 0

        private fun begin(ms: Long, p: Double, lo: Int, hi: Int, changed: Int, up: Int) {
            active = true; startMs = ms; lastMs = ms; farMs = ms; looks = 1; startPos = p; pos = p; far = p
            startLo = lo; startHi = hi; lead = 0; dir = 0; peak = changed; upSum = 0; upN = 0
            if (up >= 0) { upSum = up.toLong(); upN = 1 }
        }

        private fun finish(): Stroke? {
            if (!active) return null
            active = false
            if (dir == 0) return null
            val travel = maxOf(((far - startPos) * dir).toInt(), lead)
            val ms = farMs - startMs                 // to where it got furthest: the arm turning back is not part of the sweep
            if (travel < minTravel || looks < minLooks || ms > maxMs) return null
            return Stroke(axis, dir, travel, ms.toInt(), looks, peak, if (upN > 0) (upSum / upN).toInt() else -1)
        }

        /** End whatever stroke is open (the step is over). */
        fun flush(): Stroke? = finish()

        /** One look: [changed] squares, their centre [p] and spread [lo]..[hi] along this axis (0..1000), [up] the centre along the
         *  other axis. Returns a stroke when one just ended. */
        fun feed(ms: Long, changed: Int, p: Int, lo: Int, hi: Int, up: Int): Stroke? {
            var out: Stroke? = null
            if (active && ms - lastMs > gapMs) out = finish()
            if (changed > hardMax) { active = false; return out }                 // the whole picture changed: a body, the light
            if (p < 0 || changed < minChanged) return out
            if (!active) { begin(ms, p.toDouble(), lo, hi, changed, up); return out }
            pos = pos * 0.4 + p * 0.6
            if (dir == 0) {
                if (abs(pos - startPos) >= 30) { dir = if (pos > startPos) 1 else -1; far = pos; farMs = ms }
            } else {
                if ((pos - far) * dir > 0) { far = pos; farMs = ms }
                if ((pos - far) * dir < -turnBack) {                                  // turned round: keep what came before
                    val farNow = far; val ms0 = farMs; val d = dir
                    out = finish() ?: out
                    begin(ms0, farNow, lo, hi, changed, up); dir = -d; far = pos
                }
            }
            looks++; lastMs = ms; peak = maxOf(peak, changed)
            if (up >= 0) { upSum += up; upN++ }
            if (dir != 0) lead = maxOf(lead, if (dir > 0) hi - startHi else startLo - lo)
            return out
        }
    }

    /** A camera look (MotionFeatures.Look) as both recorders take it: centre and spread along x and along y, 0..1000. */
    data class Axes(val changed: Int, val x: Int, val xLo: Int, val xHi: Int, val y: Int, val yLo: Int, val yHi: Int) {
        companion object {
            fun of(changed: Int, cx: Int, cy: Int, minX: Int, maxX: Int, minY: Int, maxY: Int,
                   gw: Int = MotionFeatures.GW, gh: Int = MotionFeatures.GH): Axes =
                if (cx < 0 || cy < 0 || maxX < 0 || maxY < 0) Axes(changed, -1, -1, -1, -1, -1, -1)
                else Axes(changed, cx, minX * 1000 / gw, (maxX + 1) * 1000 / gw, cy, minY * 1000 / gh, (maxY + 1) * 1000 / gh)
        }
    }

    // ---------------------------------------------------------------- the script

    /** One step on the mirror's screen. [kind] null = no gesture (get ready, stand still); [dir] -1 = towards the person's left. */
    data class Step(val id: String, val title: String, val detail: String, val kind: String?, val dir: Int, val seconds: Int,
                    val target: Int = 0, val optional: Boolean = false)

    val STEPS = listOf(
        Step("ready", "Gesture setup", "Stand where you usually stand, about an arm's length from the mirror", null, 0, 6),
        Step("still", "Stand still", "Arms down for a moment", null, 0, 4),
        Step("arm_left", "Swipe towards your left", "Sweep your whole arm across your chest, then let it come back", "arm", -1, 60, 10),
        Step("arm_right", "Swipe towards your right", "Sweep your whole arm across your chest, then let it come back", "arm", 1, 60, 10),
        Step("hand_left", "Flick your hand to your left", "A small, quick flick at chest height", "hand", -1, 45, 10, optional = true),
        Step("hand_right", "Flick your hand to your right", "A small, quick flick at chest height", "hand", 1, 45, 10, optional = true),
    )

    /** An optional step with no stroke at all after this long is skipped. */
    const val SKIP_AFTER_MS = 20_000L

    /**
     * One setup run, driven by time ([tick]) and camera looks ([look]). The screen reads [step], [count], [target], [secondsLeft],
     * [gotItMs]; when [done] it has [strokes] per step for [fit].
     */
    class Session(val startMs: Long) {
        var stepIndex = 0; private set
        var stepStartMs = startMs; private set
        var done = false; private set
        /** Strokes seen per gesture step, both axes. */
        val strokes = linkedMapOf<String, MutableList<Stroke>>()
        val skipped = mutableListOf<String>()
        /** Changed squares while standing still, for the result (how quiet the room is). */
        var stillMax = 0; private set
        var gotItMs = Long.MIN_VALUE / 2; private set
        private var lastLookMs = startMs
        private var recX: Recorder? = null; private var recY: Recorder? = null

        val step: Step get() = STEPS[stepIndex]
        val target: Int get() = step.target
        fun secondsLeft(ms: Long): Int = maxOf(0, ((stepStartMs + step.seconds * 1000L - ms + 999) / 1000).toInt())

        /** Sweeps counted in this step so far: on each axis, strokes the same way as that axis's first one; the larger of the two. */
        val count: Int get() = countOf(strokes[step.id] ?: emptyList())

        private fun recorders(kind: String) {
            recX = if (kind == "hand") Recorder('x', minChanged = 2, hardMax = 60, minTravel = 100, maxMs = 2000) else Recorder('x')
            recY = if (kind == "hand") Recorder('y', minChanged = 2, hardMax = 60, minTravel = 100, maxMs = 2000) else Recorder('y')
        }

        private fun add(s: Stroke?) {
            s ?: return
            val list = strokes.getOrPut(step.id) { mutableListOf() }
            val before = countOf(list)
            list.add(s)
            if (countOf(list) > before) gotItMs = lastLookMs
        }

        private fun next(ms: Long) {
            if (step.kind != null) { add(recX?.flush()); add(recY?.flush()) }
            recX = null; recY = null
            if (stepIndex == STEPS.lastIndex) { done = true; return }
            stepIndex++; stepStartMs = ms
            step.kind?.let { recorders(it) }
        }

        /** Move on when the step's time is up, its target is reached, or an optional step has had nothing for a while. */
        fun tick(ms: Long) {
            if (done) return
            val s = step
            val reached = s.target > 0 && count >= s.target
            val timeUp = ms - stepStartMs >= s.seconds * 1000L
            val nothing = s.optional && ms - stepStartMs >= SKIP_AFTER_MS && (strokes[s.id]?.isEmpty() != false)
            if (nothing) skipped.add(s.id)
            if (reached || timeUp || nothing) {
                // a little pause after the last sweep, so its "got it" shows before the next prompt
                if (reached && ms - gotItMs < 600) return
                next(ms)
            }
        }

        /** Stop early (Home Assistant pressed stop): nothing is fitted. */
        fun stop() { done = true }

        fun look(ms: Long, a: Axes) {
            if (done) return
            lastLookMs = ms
            if (step.id == "still") stillMax = maxOf(stillMax, a.changed)
            if (step.kind == null) return
            add(recX?.feed(ms, a.changed, a.x, a.xLo, a.xHi, a.y))
            add(recY?.feed(ms, a.changed, a.y, a.yLo, a.yHi, a.x))
            tick(ms)
        }
    }

    /** On each axis, the strokes the same way as that axis's first stroke; the count is the larger of the two. */
    fun countOf(list: List<Stroke>): Int = listOf('x', 'y').maxOf { ax ->
        val on = list.filter { it.axis == ax }
        val first = on.firstOrNull()?.dir ?: 0
        on.count { it.dir == first }
    }

    // ---------------------------------------------------------------- fitting

    /** What a setup decided. [ok] false = not enough sweeps: nothing changes and [problem] says why. */
    data class Fit(
        val ok: Boolean, val problem: String?, val rot: Int, val mirrored: Boolean,
        val armTravel: Int?, val armMs: Int?, val handTravel: Int?, val handMs: Int?,
        val newSamples: List<Sample>, val pool: List<Sample>,
        val caughtArm: Int, val arms: Int, val caughtHand: Int, val hands: Int,
    )

    /** Which camera axis a turn reads sideways ([SwipeLogic.sideways]): 90 and 270 use y, 0 and 180 use x. */
    fun axisOf(rot: Int): Char = if (rot == 90 || rot == 270) 'y' else 'x'

    /** A camera-axis direction as [SwipeLogic.sideways] gives it for [rot] (90 and 180 count the axis backwards). */
    fun sidewaysDir(rawDir: Int, rot: Int): Int = if (rot == 90 || rot == 180) -rawDir else rawDir

    /** The [p]th percentile (0..100) of [v], nearest rank; 0 for none. */
    fun percentile(v: List<Int>, p: Int): Int {
        if (v.isEmpty()) return 0
        val s = v.sorted()
        val i = ((p / 100.0) * (s.size - 1) + 0.5).toInt().coerceIn(0, s.lastIndex)
        return s[i]
    }

    private fun median(v: List<Int>): Int = percentile(v, 50)

    /**
     * Fit a finished [session] given the mirror's current [rot] and [mirrored] and its sample [pool]. Pure.
     */
    fun fit(session: Session, rot: Int, mirrored: Boolean, pool: List<Sample>): Fit {
        val gestureSteps = STEPS.filter { it.kind != null }
        val armSteps = gestureSteps.filter { it.kind == "arm" }
        // 1. the sideways axis: where the arm steps' counted sweeps went furthest, all together
        fun score(ax: Char): Long = armSteps.sumOf { st ->
            val on = (session.strokes[st.id] ?: emptyList()).filter { it.axis == ax }
            val first = on.firstOrNull()?.dir ?: 0
            on.filter { it.dir == first }.sumOf { it.travel.toLong() }
        }
        val axis = if (score('y') >= score('x')) 'y' else 'x'
        val newRot = if (axisOf(rot) == axis) rot else if (axis == 'y') 270 else 0
        // 2. mirrored: in each step, the sweep is the first stroke and usually the quicker direction
        var votesMirror = 0; var votesNormal = 0
        for (st in gestureSteps) {
            val on = (session.strokes[st.id] ?: emptyList()).filter { it.axis == axis }
            if (on.isEmpty()) continue
            fun vote(rawDir: Int, weight: Int) {
                val d = sidewaysDir(rawDir, newRot)
                // personDir = mirrored ? d : -d must equal the prompt's direction
                if (d == st.dir) votesMirror += weight else votesNormal += weight
            }
            vote(on.first().dir, 2)
            val pos = on.filter { it.dir > 0 }.map { it.ms }; val neg = on.filter { it.dir < 0 }.map { it.ms }
            if (pos.size >= 2 && neg.size >= 2 && median(pos) != median(neg)) vote(if (median(pos) < median(neg)) 1 else -1, 1)
        }
        val newMirrored = if (votesMirror == votesNormal) mirrored else votesMirror > votesNormal
        // 3. the sweeps, as the person made them
        val fresh = mutableListOf<Sample>()
        for (st in gestureSteps) {
            for (s in (session.strokes[st.id] ?: emptyList()).filter { it.axis == axis }) {
                val d = sidewaysDir(s.dir, newRot)
                val person = if (newMirrored) d else -d
                if (person == st.dir) fresh.add(Sample(st.kind!!, person, s.travel, s.ms, s.looks, s.peak, s.up))
            }
        }
        val armL = fresh.count { it.kind == "arm" && it.dir < 0 }; val armR = fresh.count { it.kind == "arm" && it.dir > 0 }
        if (armL < MIN_PER_DIR || armR < MIN_PER_DIR) {
            val problem = "Saw $armL swipes towards your left and $armR towards your right; at least $MIN_PER_DIR of each are needed"
            return Fit(false, problem, rot, mirrored, null, null, null, null, emptyList(), pool, 0, armL + armR, 0, 0)
        }
        // 4. thresholds from the whole pool (this session included)
        val all = (pool + fresh).takeLast(POOL_MAX)
        fun limits(kind: String, tLo: Int, tHi: Int, mLo: Int, mHi: Int): Pair<Int, Int>? {
            val k = all.filter { it.kind == kind }
            if (k.count { it.dir < 0 } < MIN_PER_DIR || k.count { it.dir > 0 } < MIN_PER_DIR) return null
            val travel = (0.6 * percentile(k.map { it.travel }, 20)).toInt().coerceIn(tLo, tHi)
            val ms = (1.5 * percentile(k.map { it.ms }, 90)).toInt().coerceIn(mLo, mHi)
            return travel to ms
        }
        val arm = limits("arm", 200, 500, 600, 2500)
        val hand = limits("hand", 120, 350, 400, 1500)
        fun caught(kind: String, lim: Pair<Int, Int>?, defTravel: Int, defMs: Int): Int {
            val t = lim?.first ?: defTravel; val m = lim?.second ?: defMs
            return fresh.count { it.kind == kind && it.travel >= t && it.ms <= m && it.looks >= 3 }
        }
        return Fit(true, null, newRot, newMirrored, arm?.first, arm?.second, hand?.first, hand?.second, fresh, all,
            caught("arm", arm, 350, 1500), armL + armR, caught("hand", hand, 200, 800), fresh.count { it.kind == "hand" })
    }

    // ---------------------------------------------------------------- keeping samples on the mirror

    /** The pool as one settings string: `a,-1,520,430,7,40,500;h,1,...` (kind letter, dir, travel, ms, looks, peak, up). */
    fun encode(pool: List<Sample>): String = pool.takeLast(POOL_MAX).joinToString(";") {
        "${if (it.kind == "hand") 'h' else 'a'},${it.dir},${it.travel},${it.ms},${it.looks},${it.peak},${it.up}"
    }

    /** [encode] backwards; anything that does not parse is dropped. */
    fun decode(text: String?): List<Sample> = (text ?: "").split(';').mapNotNull { row ->
        val p = row.split(',')
        if (p.size != 7) return@mapNotNull null
        val n = p.drop(1).map { it.toIntOrNull() ?: return@mapNotNull null }
        val kind = when (p[0]) { "a" -> "arm"; "h" -> "hand"; else -> return@mapNotNull null }
        if (n[0] != -1 && n[0] != 1) return@mapNotNull null
        Sample(kind, n[0], n[1], n[2], n[3], n[4], n[5])
    }.takeLast(POOL_MAX)
}
