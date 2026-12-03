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

    /** One sweep the person made, as it is kept on the mirror: [kind] "arm", "hand" or "up" (a sweep up or down), [dir] -1 =
     *  towards their left (or upwards), +1 = right (or downwards). */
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
     * The earlier, timed script (app 1.0: not used by the mirror's screen since Dec 2, kept with its tests until the one-at-a-time
     * setup below has proved itself). One setup run, driven by time ([tick]) and camera looks ([look]). The screen reads [step], [count], [target], [secondsLeft],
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

    // ---------------------------------------------------------------- one sweep at a time (owner, Dec 2)

    /**
     * The timed script above counted the arm coming back, and anything else that moved, as sweeps (the tested mirror took 40
     * "sweeps" in two minutes and fitted the loosest numbers it allows). So setup became one sweep at a time: the person picks a
     * gesture, stands still, makes ONE sweep, sees what was caught, and keeps it (a click in Home Assistant, or a hand raised to
     * their head) or does it again. Only kept sweeps are learned from, and each is labelled with the gesture it was meant to be.
     */
    data class Gesture(val id: String, val title: String, val detail: String,
                       /** "arm", "hand" or "up" (a sweep up or down). */ val kind: String,
                       /** -1 = towards the person's left, or upwards; +1 = their right, or downwards. */ val dir: Int)

    val GESTURES = listOf(
        Gesture("arm_left", "Swipe towards your left", "Sweep your whole arm across your chest, then let it come back", "arm", -1),
        Gesture("arm_right", "Swipe towards your right", "Sweep your whole arm across your chest, then let it come back", "arm", 1),
        Gesture("up", "Swipe up", "Raise your hand from your waist to your shoulder, quickly, then let it drop", "up", -1),
        Gesture("down", "Swipe down", "Start with your hand at your shoulder and bring it down to your waist, quickly", "up", 1),
    )       // hand flicks were taken out (owner, Dec 2): major movements only

    /** The longest a fitted sweep may take, whatever setup saw (also applied to numbers saved before this limit). */
    const val ARM_MS_MAX = 1500
    const val UP_MS_MAX = 1200

    /** Sweeps of one gesture a setup asks for; [MIN_PER_DIR] are enough to learn from. */
    const val TARGET = 10

    /** What the camera caught of one sweep: along each of its axes, the first stroke that went most of the way of the longest one
     *  (so the arm being lifted before the sweep, and its coming back after, are not it). */
    data class Capture(val x: Stroke?, val y: Stroke?) {
        val best: Stroke? get() = listOfNotNull(x, y).maxByOrNull { it.travel }
        fun on(axis: Char): Stroke? = if (axis == 'x') x else y
    }

    /** The sweep among [strokes] of one axis: the first that travelled at least 70 % as far as the longest. */
    fun sweepOf(strokes: List<Stroke>): Stroke? {
        val longest = strokes.maxOfOrNull { it.travel } ?: return null
        return strokes.first { it.travel * 10 >= longest * 7 }
    }

    /**
     * One setup, a sweep at a time. Driven by camera looks ([look]) and by the person ([pick], [keep], [redo]). Phases: PICK (no
     * gesture chosen, or every gesture has its [TARGET]), SETTLE (wait until the picture has been still for [settleMs]), GO (the
     * sweep: everything that moves is recorded until it has been still again for [endMs], at most [maxMs]), CAUGHT (waiting for
     * keep or redo; what moves now is ignored, so the hand going up to the head is not a sweep).
     */
    class Manual(val settleMs: Long = 600, val endMs: Long = 500, val maxMs: Long = 5000, val busyMin: Int = 5, val caughtForMs: Long = 20_000) {
        enum class Phase { PICK, SETTLE, GO, CAUGHT }
        var phase = Phase.PICK; private set
        var gesture: Gesture? = null; private set
        var caught: Capture? = null; private set
        var done = false; private set
        /** Kept sweeps per gesture id. */
        val kept = linkedMapOf<String, MutableList<Capture>>()
        /** Sweeps made but not kept (done again, or left too long). */
        var redone = 0; private set
        /** Tries where nothing that could be a sweep was seen. */
        var missed = 0; private set
        var phaseMs = 0L; private set
        private var lastBusyMs = Long.MIN_VALUE / 2
        private var firstMoveMs = 0L; private var moved = false
        private var recX = Recorder('x'); private var recY = Recorder('y')
        private val seenX = ArrayList<Stroke>(); private val seenY = ArrayList<Stroke>()

        fun count(id: String): Int = kept[id]?.size ?: 0

        private fun settle(ms: Long) { phase = Phase.SETTLE; phaseMs = ms; lastBusyMs = ms; caught = null }

        /** Choose the gesture to teach next. False for an id that is not one. */
        fun pick(id: String, ms: Long): Boolean {
            gesture = GESTURES.firstOrNull { it.id == id } ?: return false
            settle(ms)
            return true
        }

        private fun arm(ms: Long) {
            val hand = gesture?.kind == "hand"
            recX = if (hand) Recorder('x', minChanged = 2, hardMax = 60, minTravel = 100, maxMs = 2000) else Recorder('x')
            recY = if (hand) Recorder('y', minChanged = 2, hardMax = 60, minTravel = 100, maxMs = 2000) else Recorder('y')
            seenX.clear(); seenY.clear(); moved = false
            phase = Phase.GO; phaseMs = ms
        }

        /** Keep the sweep that was caught. Then the same gesture again, or the next one that still wants sweeps, or PICK when all have theirs. */
        fun keep(ms: Long): Boolean {
            val g = gesture ?: return false
            val c = caught ?: return false
            if (phase != Phase.CAUGHT) return false
            kept.getOrPut(g.id) { mutableListOf() }.add(c)
            if (count(g.id) >= TARGET) {
                val next = GESTURES.firstOrNull { count(it.id) < TARGET && GESTURES.indexOf(it) > GESTURES.indexOf(g) }
                    ?: GESTURES.firstOrNull { count(it.id) < TARGET }
                if (next == null) { gesture = null; phase = Phase.PICK; phaseMs = ms; caught = null; return true }
                gesture = next
            }
            settle(ms)
            return true
        }

        /** Throw the caught sweep away and try again. */
        fun redo(ms: Long): Boolean {
            if (phase != Phase.CAUGHT && phase != Phase.GO) return false
            if (phase == Phase.CAUGHT) redone++
            settle(ms)
            return true
        }

        fun stop() { done = true }

        fun look(ms: Long, a: Axes) {
            if (done) return
            val busy = a.changed >= busyMin
            when (phase) {
                Phase.PICK -> { }
                Phase.SETTLE -> {
                    if (busy) lastBusyMs = ms
                    else if (ms - lastBusyMs >= settleMs) arm(ms)
                }
                Phase.GO -> {
                    recX.feed(ms, a.changed, a.x, a.xLo, a.xHi, a.y)?.let { seenX.add(it) }
                    recY.feed(ms, a.changed, a.y, a.yLo, a.yHi, a.x)?.let { seenY.add(it) }
                    if (busy) { if (!moved) { moved = true; firstMoveMs = ms }; lastBusyMs = ms }
                    if (moved && (ms - lastBusyMs >= endMs || ms - firstMoveMs >= maxMs)) {
                        recX.flush()?.let { seenX.add(it) }; recY.flush()?.let { seenY.add(it) }
                        val c = Capture(sweepOf(seenX), sweepOf(seenY))
                        if (c.best == null) { missed++; settle(ms) }             // something moved, but nothing went far enough
                        else { caught = c; phase = Phase.CAUGHT; phaseMs = ms }
                    }
                }
                Phase.CAUGHT -> if (ms - phaseMs >= caughtForMs) { redone++; settle(ms) }      // left unanswered: not kept
            }
        }
    }

    /** What a one-at-a-time setup decided. [ok] false = not enough kept arm sweeps: nothing changes. */
    data class ManualFit(
        val ok: Boolean, val problem: String?, val rot: Int, val mirrored: Boolean,
        val armTravel: Int?, val armMs: Int?, val handTravel: Int?, val handMs: Int?, val upTravel: Int?, val upMs: Int?,
        val newSamples: List<Sample>, val pool: List<Sample>,
        /** Kept sweeps per gesture id, and how many of them went the way the rest did (the others are left out as slips). */
        val keptCount: Map<String, Int>, val used: Map<String, Int>,
    )

    /** Which way a stroke along the camera's up-and-down axis goes in the upright picture ([SwipeLogic.vertical]): -1 = up. */
    fun verticalDir(rawDir: Int, rot: Int): Int = if (rot == 270 || rot == 180) -rawDir else rawDir

    /**
     * Fit what a [Manual] setup kept, given the mirror's current [rot] and [mirrored] and its sample [pool]. Pure.
     * - The sideways axis is where the arm sweeps went furthest (and the up/down sweeps least).
     * - With up/down sweeps kept, the camera's turn is the one of that axis's two in which "up" goes up; otherwise the current
     *   turn is kept when its axis matches (else 270 for y, 0 for x).
     * - Mirrored is what makes most left/right sweeps go the way they were meant.
     * - The limits come from the pool as before: travel 60 % of the 20th percentile, time 1.5 x the 90th, clamped.
     */
    fun fitManual(kept: Map<String, List<Capture>>, rot: Int, mirrored: Boolean, pool: List<Sample>): ManualFit {
        val keptCount = GESTURES.associate { it.id to (kept[it.id]?.size ?: 0) }
        fun of(kind: String) = GESTURES.filter { it.kind == kind }
        fun travelOn(gs: List<Gesture>, ax: Char): Long = gs.sumOf { g -> (kept[g.id] ?: emptyList()).sumOf { (it.on(ax)?.travel ?: 0).toLong() } }
        val side = of("arm") + of("hand"); val upDown = of("up")
        val scoreY = travelOn(side, 'y') + travelOn(upDown, 'x'); val scoreX = travelOn(side, 'x') + travelOn(upDown, 'y')
        val axis = if (scoreY >= scoreX) 'y' else 'x'
        val other = if (axis == 'y') 'x' else 'y'
        // the camera's turn: of this axis's two, the one where the sweeps up went up
        val pair = if (axis == 'y') listOf(270, 90) else listOf(0, 180)
        fun upVotes(r: Int): Int = upDown.sumOf { g -> (kept[g.id] ?: emptyList()).count { c -> c.on(other)?.let { verticalDir(it.dir, r) == g.dir } == true } }
        val newRot = when {
            upVotes(pair[0]) > upVotes(pair[1]) -> pair[0]
            upVotes(pair[1]) > upVotes(pair[0]) -> pair[1]
            axisOf(rot) == axis -> rot
            else -> pair[0]
        }
        // mirrored: what makes most left/right sweeps go the way they were meant
        var votesMirror = 0; var votesNormal = 0
        for (g in side) for (c in kept[g.id] ?: emptyList()) {
            val s = c.on(axis) ?: continue
            if (sidewaysDir(s.dir, newRot) == g.dir) votesMirror++ else votesNormal++
        }
        val newMirrored = if (votesMirror == votesNormal) mirrored else votesMirror > votesNormal
        // the sweeps as the person made them; one that went the other way from the rest is a slip and is left out
        val fresh = mutableListOf<Sample>()
        val used = linkedMapOf<String, Int>()
        for (g in GESTURES) {
            var n = 0
            for (c in kept[g.id] ?: emptyList()) {
                if (g.kind == "up") {
                    val s = c.on(other) ?: continue
                    if (verticalDir(s.dir, newRot) != g.dir) continue
                    fresh.add(Sample("up", g.dir, s.travel, s.ms, s.looks, s.peak, s.up)); n++
                } else {
                    val s = c.on(axis) ?: continue
                    val d = sidewaysDir(s.dir, newRot)
                    if ((if (newMirrored) d else -d) != g.dir) continue
                    fresh.add(Sample(g.kind, g.dir, s.travel, s.ms, s.looks, s.peak, s.up)); n++
                }
            }
            used[g.id] = n
        }
        val armL = used["arm_left"] ?: 0; val armR = used["arm_right"] ?: 0
        if (armL < MIN_PER_DIR || armR < MIN_PER_DIR) {
            val problem = "Kept $armL swipes towards your left and $armR towards your right; at least $MIN_PER_DIR of each are needed"
            return ManualFit(false, problem, rot, mirrored, null, null, null, null, null, null, emptyList(), pool, keptCount, used)
        }
        val all = (pool + fresh).takeLast(POOL_MAX)
        fun limits(kind: String, tLo: Int, tHi: Int, mLo: Int, mHi: Int): Pair<Int, Int>? {
            val k = all.filter { it.kind == kind }
            if (k.count { it.dir < 0 } < MIN_PER_DIR || k.count { it.dir > 0 } < MIN_PER_DIR) return null
            // time: 1.5 x the 75th percentile, and never more than ARM_MS_MAX / UP_MS_MAX. The first mirror setup learned 2.5 s from a
            // few slow sweeps, and a time that long lets someone walking by pass for a sweep
            return (0.6 * percentile(k.map { it.travel }, 20)).toInt().coerceIn(tLo, tHi) to (1.5 * percentile(k.map { it.ms }, 75)).toInt().coerceIn(mLo, mHi)
        }
        val arm = limits("arm", 200, 500, 600, ARM_MS_MAX)
        val hand = limits("hand", 120, 350, 400, 1500)
        val up = limits("up", 200, 500, 400, UP_MS_MAX)
        return ManualFit(true, null, newRot, newMirrored, arm?.first, arm?.second, hand?.first, hand?.second, up?.first, up?.second,
            fresh, all, keptCount, used)
    }

    // ---------------------------------------------------------------- keeping samples on the mirror

    /** The pool as one settings string: `a,-1,520,430,7,40,500;h,1,...` (kind letter, dir, travel, ms, looks, peak, up). */
    fun encode(pool: List<Sample>): String = pool.takeLast(POOL_MAX).joinToString(";") {
        "${when (it.kind) { "hand" -> 'h'; "up" -> 'v'; else -> 'a' }},${it.dir},${it.travel},${it.ms},${it.looks},${it.peak},${it.up}"
    }

    /** [encode] backwards; anything that does not parse is dropped. */
    fun decode(text: String?): List<Sample> = (text ?: "").split(';').mapNotNull { row ->
        val p = row.split(',')
        if (p.size != 7) return@mapNotNull null
        val n = p.drop(1).map { it.toIntOrNull() ?: return@mapNotNull null }
        val kind = when (p[0]) { "a" -> "arm"; "h" -> "hand"; "v" -> "up"; else -> return@mapNotNull null }
        if (n[0] != -1 && n[0] != 1) return@mapNotNull null
        Sample(kind, n[0], n[1], n[2], n[3], n[4], n[5])
    }.takeLast(POOL_MAX)
}
