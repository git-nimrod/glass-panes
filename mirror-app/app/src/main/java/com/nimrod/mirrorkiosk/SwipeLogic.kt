package com.nimrod.mirrorkiosk

import kotlin.math.abs

/**
 * Swipes from motion, not from a body model. Started from the detector tried on the Nov 26 recording on the tested mirror (internal
 * research note gesture-control.md: 6 of 6 swipes, no false one while standing still, waving, raising a hand or walking past), then
 * made sturdier on Nov 28 after it felt flimsy on the mirror. Pure, so it is unit-tested.
 *
 * Each camera look gives how many squares of a 32 x 24 brightness grid changed, where they sit on average and how far they spread
 * (MotionFeatures). A stroke is a run of looks whose changes keep moving one way across the picture; it is a swipe when it travels
 * far enough, quickly enough, over enough looks. What changed on Nov 28, and why:
 * - A look with too little change (motion blur, the hand leaving the picture for a moment) no longer ends the stroke; only
 *   [gapMs] with no usable look does. One weak look in the middle used to throw a good swipe away.
 * - The distance is the further of the centre's travel and the leading edge's travel. The centre is pulled back by the shoulder
 *   and the body moving a little; the hand's edge is not. An arm that starts outside the picture still shows its edge travelling.
 * - The position is smoothed, and a stroke only turns round when it goes back [turnBack] from the furthest point it reached, so
 *   jitter can no longer split one sweep into two (which could fire twice, or not at all).
 * - "A body, not an arm" is now many changed squares AND spread over nearly the person's whole height ([tall]). A person close to
 *   the mirror moves more squares with one arm than the old fixed 100 allowed; walking past still spans head to feet.
 * - Three looks are enough (a dim room drops the camera to 7.5 frames a second) and a stroke may take up to [maxMs].
 * - After a swipe, the same way again within [repeatMs] is the same sweep, and the other way within [returnMs] is the arm coming back.
 * Dec 2: swipes no longer lean on presence ("someone there" is any movement in the last half minute, so walking through the room
 * opened that gate by itself). The detector decides alone whether a stroke is a person sweeping or a person walking: see
 * [Detector.quietMs]. A swipe is answered when the sweep is over, about a fifth of a second after the hand stops.
 * Strokes that came close but did not count are tallied by reason ([misses]), numbers only, for the next round of tuning.
 */
object SwipeLogic {
    /** Where the changes sit along the person's sideways line, 0..1000 across the upright picture, from the camera grid's centre
     *  (cx, cy) and how the camera is turned ([rot], as the camera check saved it). -1 when nothing changed. */
    fun sideways(cx: Int, cy: Int, rot: Int): Int {
        if (cx < 0 || cy < 0) return -1
        return when (rot) { 90 -> 1000 - cy; 180 -> 1000 - cx; 270 -> cy; else -> cx }
    }

    /** The changed squares' spread along the person's sideways line (low, high, 0..1000) and whether they span nearly the person's
     *  whole height, from a camera look's grid extents. null when nothing changed. */
    fun spread(minX: Int, maxX: Int, minY: Int, maxY: Int, rot: Int, gw: Int = MotionFeatures.GW, gh: Int = MotionFeatures.GH): Triple<Int, Int, Boolean>? {
        if (maxX < 0 || maxY < 0) return null
        val xLo = minX * 1000 / gw; val xHi = (maxX + 1) * 1000 / gw
        val yLo = minY * 1000 / gh; val yHi = (maxY + 1) * 1000 / gh
        return when (rot) {
            90 -> Triple(1000 - yHi, 1000 - yLo, xHi - xLo >= TALL)
            270 -> Triple(yLo, yHi, xHi - xLo >= TALL)
            180 -> Triple(1000 - xHi, 1000 - xLo, yHi - yLo >= TALL)
            else -> Triple(xLo, xHi, yHi - yLo >= TALL)
        }
    }

    /** Changes spread over this much of the person's height (of 1000) are a whole body, when there are many of them. */
    const val TALL = 800

    /** The same for up-and-down swipes: the changed squares' spread up and down the upright picture (low = nearer the top, high,
     *  0..1000, as [vertical]) and whether they span nearly the picture's whole width. null when nothing changed. */
    fun spreadUp(minX: Int, maxX: Int, minY: Int, maxY: Int, rot: Int, gw: Int = MotionFeatures.GW, gh: Int = MotionFeatures.GH): Triple<Int, Int, Boolean>? {
        if (maxX < 0 || maxY < 0) return null
        val xLo = minX * 1000 / gw; val xHi = (maxX + 1) * 1000 / gw
        val yLo = minY * 1000 / gh; val yHi = (maxY + 1) * 1000 / gh
        return when (rot) {
            90 -> Triple(xLo, xHi, yHi - yLo >= TALL)
            270 -> Triple(1000 - xHi, 1000 - xLo, yHi - yLo >= TALL)
            180 -> Triple(1000 - yHi, 1000 - yLo, xHi - xLo >= TALL)
            else -> Triple(yLo, yHi, xHi - xLo >= TALL)
        }
    }

    /** With "close only" on, a sweep must move at least this many squares at its busiest look: a hand or an arm near the mirror.
     *  A hand across the room moves 2 to 6. */
    const val CLOSE_MIN = 10

    /** Where the changes sit up and down the upright picture, 0 (top) to 1000 (floor), from how the camera is turned (the same turn
     *  as [sideways]: 270 = the picture turned a quarter back, so the top is the camera grid's right side). -1 when nothing changed. */
    fun vertical(cx: Int, cy: Int, rot: Int): Int {
        if (cx < 0 || cy < 0) return -1
        return when (rot) { 90 -> cx; 180 -> 1000 - cy; 270 -> 1000 - cx; else -> cy }
    }

    /** A stroke along the upright picture (+1 = towards its right edge) as the person sees it: +1 = to their right. A normal camera
     *  shows their right on the picture's left; a [mirrored] picture already looks like a mirror. */
    fun personDir(pictureDir: Int, mirrored: Boolean): Int = if (mirrored) pictureDir else -pictureDir

    /**
     * The owner's swipe settings (GET /gesture/tune): arm sweeps and hand flicks each on or off, and how far and fast a sweep must be.
     * "high" counts a shorter, slower sweep (80 % of the distance, a quarter more time); "low" wants a longer, quicker one.
     */
    data class Tuning(
        val arms: Boolean = true, val hands: Boolean = true, val sensitivity: String = "normal",
        /** Fitted by gesture setup on this mirror (GestureSetup.fit): how far (of 1000) and how long (ms) a sweep may be. null =
         *  the built-in 350 / 1500 for an arm and 200 / 800 for a hand. Sensitivity still scales them. */
        val armTravel: Int? = null, val armMs: Int? = null, val handTravel: Int? = null, val handMs: Int? = null,
        /** The gesture zone (owner, Dec 2): a sweep must begin inside the middle [band] per cent of the picture's width (50 to
         *  100; 100 = anywhere), and with [closeOnly] it must be made near the mirror ([CLOSE_MIN]). Presence keeps the whole picture. */
        val band: Int = 80, val closeOnly: Boolean = true,
        /** Swipes up and down are looked for too (what they do is Gestures' business). */
        val upDown: Boolean = false,
        /** Fitted by gesture setup for sweeps up and down; null = the built-in 350 / 800. */
        val upTravel: Int? = null, val upMs: Int? = null,
        /**
         * With the pose check on: how wide gesture setup measured the person's shoulders (thousandths of the picture). Someone
         * who stands close fills the picture, and one arm then moves more squares, over more of their height, than the "a body,
         * not an arm" rule allows: on the tested mirror (shoulders 486, Dec 2) it turned away 7 of 11 real sweeps. The pose check
         * already says whether a person is standing there, so with it the rule is only "the whole picture changed", scaled to
         * how big the person is. null = no pose check: the rule as before.
         */
        val standing: Int? = null,
        /** The swipe area's sides as the person marked them in gesture setup (where a sweep may begin, 0..1000 across the
         *  picture); null = the middle [band] per cent. */
        val bandLo: Int? = null, val bandHi: Int? = null,
    )

    /** How far a sweep must go for each sensitivity, as a share of the normal distance (the time allowed changes the other way). */
    val SENSITIVITY = mapOf("low" to 1.25, "normal" to 1.0, "high" to 0.8)

    /** The camera turns [sideways] knows: how the picture is turned from upright. */
    val ROTATIONS = setOf(0, 90, 180, 270)

    /**
     * One stroke that went at least half way, and what became of it: [result] is "swipe" or the first rule that turned it away
     * (the names in [Detector.misses]). Numbers only. Kept so the rules can be tuned from what really happened at a mirror
     * instead of from guesses (research report, Dec 2: "log the first rule that rejected each stroke").
     */
    data class StrokeRecord(val ms: Long, val detector: String, val result: String, val dir: Int, val travel: Int, val durMs: Int,
                            val looks: Int, val peak: Int, val start: Int)

    /** The last swipe, shared by the arm and hand detectors: a sweep both see counts once, and the arm coming back counts for neither. */
    class Gate {
        var dir = 0; var ms = Long.MIN_VALUE / 2
        /** Where the last swipe ended along the picture (0..1000), -1 once the arm is known to be back: a stroke the other way
         *  that BEGINS there is the arm coming home, however long it was held out first. */
        var end = -1
    }

    class Detector(
        val minLooks: Int = 3, val minChanged: Int = 5, val maxChanged: Int = 100, val hardMax: Int = 320,
        val minTravel: Int = 350, val maxMs: Long = 1500, val returnMs: Long = 900, val repeatMs: Long = 600,
        val gapMs: Long = 300, val turnBack: Int = 80, val gate: Gate = Gate(),
        /** A sweep counts only after the picture was quiet (fewer than [busyMin] changed squares) for [settleMs] before it began:
         *  someone stands, then sweeps. A person walking past moves the whole time, so it never settles (owner, Nov 29). */
        val settleMs: Long = 700, val busyMin: Int = 5,
        /** Within [againMs] of a swipe that counted, the next one needs only [quickSettleMs] of stillness: someone flicking through
         *  panes does not stand still for most of a second between sweeps (tested mirror, Dec 2: 19 sweeps turned away as "moving"
         *  against 8 counted). The arm coming back is still not a swipe: it starts with no stillness at all. */
        val quickSettleMs: Long = 250, val againMs: Long = 3500,
        /** For [homeMs] after a swipe, a stroke the other way that begins within [homeNear] of where the swipe ended is the arm
         *  coming back, not a swipe (see [Gate.end]). */
        val homeMs: Long = 4000, val homeNear: Int = 150,
        /**
         * A sweep also has to END (owner, Dec 2: panes switched while people walked through the room). An arm stops, drops or comes
         * back; a person walking keeps going. So a stroke that went far enough only counts once it is over: nothing usable for
         * [quietMs], the changes staying where they are for [stallMs] (the arm dropping), or the stroke turning back. One that is
         * still travelling the same way after [maxMs] is someone walking ("kept_going"). One that began in the outermost [edge] of
         * the picture, on the side it came from, is someone coming into view ("came_in"); one that ran into the far edge and then
         * went quiet for [gapMs] is someone leaving it ("walked_out": an arm that runs out of the picture comes back or drops).
         */
        val quietMs: Long = 200, val stallMs: Long = 330, val edge: Int = 50,
        /**
         * "Quiet" after a sweep means really still: fewer than [stillMax] changed squares. Looks between that and [minChanged] are
         * something still stirring (a far-off walker flickers like that); if it has not gone still [stirMs] after the last usable
         * look, the stroke is "still_moving". With [stallCounts] off, changes staying put for [stallMs] are "still_moving" as well
         * instead of an arm dropping (up and down: a raised hand must stop or come back, fiddling with your hair is not a swipe).
         */
        val stillMax: Int = 3, val stirMs: Long = 700, val stallCounts: Boolean = true,
        /** The gesture zone: a stroke must begin between [bandLo] and [bandHi] ("outside") and move at least [minPeak] squares at
         *  its busiest look ("far"). 0, 1000 and 0 = no zone. */
        val bandLo: Int = 0, val bandHi: Int = 1000, val minPeak: Int = 0,
        /** [minLooks] looks, or two looks at least [minSpanMs] apart: in a dim room the camera gives 7.5 looks a second, and a
         *  quick sweep is then only two or three of them. */
        val minSpanMs: Long = 200,
        /** "arm", "hand" or "up_down": which detector a [StrokeRecord] came from. */
        val name: String = "",
    ) {
        /** Told every stroke that counted or was turned away after going half way. */
        var onRecord: ((StrokeRecord) -> Unit)? = null
        private fun record(ms: Long, result: String) {
            onRecord?.invoke(StrokeRecord(ms, name, result, dir, best, (lastMs - startMs).toInt(), looks, peak, startPos.toInt()))
        }

        private var active = false
        private var looks = 0; private var startMs = 0L; private var lastMs = 0L
        private var startPos = 0.0; private var pos = 0.0; private var far = 0.0
        private var startLo = 0; private var startHi = 0; private var lead = 0
        private var lastLo = 0; private var lastHi = 0
        private var dir = 0; private var fired = false; private var best = 0
        private var ready = false; private var progressMs = 0L
        private var stirMsLast = 0L; private var peak = 0

        /** The most squares a look turned away as "a body" had (0 = none yet): how far the rule is from this person's sweeps. */
        var bodyPeak = 0; private set

        /** A stroke has gone far enough and only has to end to count. */
        val waiting: Boolean get() = active && ready && !fired

        /** How far the stroke under way has gone (0 when there is none). */
        val reach: Int get() = if (active) best else 0
        private var lastBusyMs = Long.MIN_VALUE / 2; private var busyBeforeStart = Long.MIN_VALUE / 2

        /** Strokes that went some way (half of [minTravel]) but did not count, by reason: short, slow, few looks, return, repeat,
         *  a body, moving just before, and the three ways of walking (kept going, came into view, walked out of it). */
        val misses = linkedMapOf("short" to 0, "slow" to 0, "few_looks" to 0, "arm_back" to 0, "same_sweep" to 0, "body" to 0, "moving" to 0,
            "kept_going" to 0, "came_in" to 0, "walked_out" to 0, "still_moving" to 0, "outside" to 0, "far" to 0)

        fun miss(why: String) { misses[why] = (misses[why] ?: 0) + 1; record(lastMs, why) }

        private fun begin(ms: Long, p: Double, lo: Int, hi: Int) {
            active = true; looks = 1; startMs = ms; lastMs = ms; startPos = p; pos = p; far = p; busyBeforeStart = lastBusyMs
            startLo = lo; startHi = hi; lastLo = lo; lastHi = hi; lead = 0; dir = 0; fired = false; best = 0
            ready = false; progressMs = ms; stirMsLast = ms; peak = 0
        }

        /** A stroke ends: if it went some way without being decided, say why. */
        private fun end() {
            if (active && !fired && dir != 0 && best >= minTravel / 2) {
                miss(when {
                    best < minTravel -> "short"
                    lastMs - startMs > maxMs -> "slow"
                    else -> "few_looks"
                })
            }
            active = false
        }

        /** The stroke's leading side is in the outermost [edge] of the picture: it may have gone out of view. */
        private fun atFarEdge() = if (dir > 0) lastHi >= 1000 - edge else lastLo <= edge

        /** A stroke that went far enough is over: is it a swipe? Decided once a stroke. */
        private fun decide(ms: Long): Int {
            fired = true
            if (dir == -gate.dir && startMs - gate.ms <= returnMs) { gate.end = -1; miss("arm_back"); return 0 }
            // the arm held out for a moment and then brought back (tested mirror, Dec 2: a pane slid back the wrong way two seconds after
            // a swipe): it starts where the swipe ended, which a new swipe the other way does not
            if (dir == -gate.dir && gate.end >= 0 && startMs - gate.ms <= homeMs && abs(startPos - gate.end) <= homeNear) { gate.end = -1; miss("arm_back"); return 0 }
            if (dir == gate.dir && ms - gate.ms <= repeatMs) { miss("same_sweep"); return 0 }
            if (startMs - busyBeforeStart < (if (ms - gate.ms <= againMs) quickSettleMs else settleMs)) { miss("moving"); return 0 }
            if (if (dir > 0) startLo <= edge else startHi >= 1000 - edge) { miss("came_in"); return 0 }
            if (startPos < bandLo || startPos > bandHi) { miss("outside"); return 0 }
            if (peak < minPeak) { miss("far"); return 0 }
            gate.dir = dir; gate.ms = ms
            gate.end = (startPos + dir * best).toInt().coerceIn(0, 1000)
            record(ms, "swipe")
            return dir
        }

        /** The old call (centre only): [lo] and [hi] are the centre too, never tall. */
        fun update(ms: Long, changed: Int, pos: Int): Int = update(ms, changed, pos, pos, pos, false)

        /**
         * Feed one look: [changed] squares, their centre [p] and spread [lo]..[hi] along the sideways line (0..1000, [sideways] and
         * [spread]), [tall] when they span nearly the person's height. +1 / -1 = a swipe along the picture, 0 = none. The answer
         * comes when the sweep is over (see [quietMs]), so a look or three after the hand stops.
         */
        fun update(ms: Long, changed: Int, p: Int, lo: Int, hi: Int, tall: Boolean): Int =
            look(ms, changed, p, lo, hi, tall).also { if (changed >= busyMin) lastBusyMs = ms }

        private fun look(ms: Long, changed: Int, p: Int, lo: Int, hi: Int, tall: Boolean): Int {
            if (changed > hardMax || (changed > maxChanged && tall)) {          // a body walking past (or the whole room changing)
                if (changed > bodyPeak) bodyPeak = changed
                if (active && !fired && best >= minTravel / 2) miss("body")
                active = false; return 0
            }
            val waiting = active && ready && !fired                              // went far enough; is it over?
            if (p < 0 || changed < minChanged) {                                // a weak look: the stroke goes on, unless it gaps
                if (changed >= stillMax) stirMsLast = ms                        // not usable, but something is still stirring
                if (waiting) {
                    if (!atFarEdge() && ms - maxOf(lastMs, stirMsLast) >= quietMs) return decide(ms)       // the hand stopped: a swipe
                    if (ms - lastMs <= gapMs) return 0
                    if (atFarEdge()) miss("walked_out")                         // ran out of the picture and never came back
                    else if (ms - lastMs > stirMs) miss("still_moving")         // never went still: not someone who swept and stopped
                    else return 0                                               // stirring: give it until [stirMs] to go still
                    fired = true
                }
                if (active && ms - lastMs > gapMs) end()
                return 0
            }
            var out = 0
            if (active && ms - lastMs > gapMs) {
                if (waiting) { miss(if (atFarEdge()) "walked_out" else "still_moving"); fired = true }     // moving again, never still
                end()
            }
            if (!active) { begin(ms, p.toDouble(), lo, hi); return out }

            pos = pos * 0.4 + p * 0.6                                           // smoothed: one jumpy look moves it only partly
            if (dir == 0) {
                if (abs(pos - startPos) >= 30) { dir = if (pos > startPos) 1 else -1; far = pos }
            } else {
                if ((pos - far) * dir > 0) far = pos
                if ((pos - far) * dir < -turnBack) {                            // turned round: a new stroke starts where this one got to
                    val farNow = far; val ms0 = lastMs
                    if (ready && !fired) out = decide(ms)                       // the arm coming back ends the sweep
                    end()
                    begin(ms0, farNow, lo, hi); dir = -dir; far = pos
                }
            }
            looks++; lastMs = ms; lastLo = lo; lastHi = hi
            if (changed > peak) peak = changed
            if (dir == 0) return out
            // the leading edge: the hand's side of the changes, from where that side started
            lead = maxOf(lead, if (dir > 0) hi - startHi else startLo - lo)
            val travel = maxOf(((far - startPos) * dir).toInt(), lead)
            if (travel > best) { best = travel; progressMs = ms }
            if (fired) return out
            if (!ready && (looks >= minLooks || (looks >= 2 && ms - startMs >= minSpanMs)) && ms - startMs <= maxMs && travel >= minTravel) ready = true
            if (ready) {
                if (progressMs - startMs > maxMs) { miss("kept_going"); fired = true }       // still going the same way: walking
                else if (ms - progressMs >= stallMs) {                                       // moving on the spot: the arm dropping
                    if (stallCounts) return decide(ms)
                    miss("still_moving"); fired = true
                }
            }
            return out
        }
    }

    /**
     * Arm swipes and hand swipes together (owner, Nov 29: arm sweeps "pretty good", hand swipes wanted too). The arm detector is the
     * one above. The hand detector takes a small, quick flick: a few squares (a hand across the room is 2 to 6 of the 32 x 24 grid),
     * a quarter of the picture's width within 0.8 s, but only at chest or shoulder height ([handTop]..[handBottom] of the upright
     * picture), never down by the floor, where a cat or a dog walks by. Both share one [Gate], so a sweep they both see counts once.
     */
    class Swipes(val handTop: Int = 120, val handBottom: Int = 650, val tuning: Tuning = Tuning()) {
        val gate = Gate()
        private val travel = SENSITIVITY[tuning.sensitivity] ?: 1.0
        private val time = 1.0 / travel
        // low: only a quick sweep (a deliberate arm crosses its distance in about 0.3 s; someone walking past takes 0.8 s or more)
        // a fitted time already matches this person; "low" then takes off a quarter instead of the fixed 600 ms
        private val armMs = tuning.armMs?.let { (it * time).toLong() } ?: if (tuning.sensitivity == "low") 600L else (1500 * time).toLong()
        // the gesture zone: the middle band of the picture's width, and (close only) a sweep big enough to be near the mirror
        private val marked = tuning.bandLo != null && tuning.bandHi != null && tuning.bandLo < tuning.bandHi
        private val bandLo = if (marked) tuning.bandLo!! else (100 - tuning.band.coerceIn(50, 100)) * 5
        private val bandHi = if (marked) tuning.bandHi!! else 1000 - bandLo
        private val peak = if (tuning.closeOnly) CLOSE_MIN else 0
        // "a body, not an arm": with the pose check, only far too many squares at once, and more are allowed the closer the person stands
        // the picture's side edges: "came into view" and "walked out of it" are for telling walkers from swipers. With the pose check
        // a person is known to be standing still there, and close up their arm starts and ends at the picture's edge (tested mirror,
        // Dec 2: 5 sweeps turned away as "came_in", and sweeps to one side ran out of picture after a quarter of it)
        private val edge = if (tuning.standing != null) -1 else 50
        private val hard = tuning.standing?.let { (320 * maxOf(1.0, it / 350.0)).toInt().coerceAtMost(600) } ?: 320
        private val body = if (tuning.standing != null) hard else 100
        // where a sideways sweep may begin. With the pose check vouching, the person was already checked to be standing in the middle
        // of the zone, and close up their arm starts out at the picture's side (tested mirror, Dec 3: every clean sweep began 93-98 %
        // across and was turned away as "outside" against the middle-half band, while 0 of 55 sweeps counted). A swipe area the person
        // marked in gesture setup still holds.
        private val startLo = if (tuning.standing != null && !marked) 0 else bandLo
        private val startHi = if (tuning.standing != null && !marked) 1000 else bandHi
        val arm = Detector(name = "arm", minTravel = ((tuning.armTravel ?: 350) * travel).toInt(), maxMs = armMs, gate = gate,
            maxChanged = body, hardMax = hard, edge = edge, bandLo = startLo, bandHi = startHi, minPeak = peak)
        /** Hand flicks: small and quick, at chest height. The mirror no longer uses them (owner, Dec 2: "a more robust set for major
         *  movements"); the detector stays for the Linux kiosk's parity cases and runs only when [Tuning.hands] is on. */
        val hand = Detector(name = "hand", minLooks = 3, minChanged = 2, maxChanged = 40, hardMax = 60, minTravel = ((tuning.handTravel ?: 200) * travel).toInt(),
            maxMs = ((tuning.handMs ?: 800) * time).toLong(), repeatMs = 900, turnBack = 60,
            gate = if (tuning.hands) gate else Gate(),
            edge = edge, bandLo = startLo, bandHi = startHi, minPeak = peak)
        /**
         * Up and down (owner, Dec 2): the same detector along the upright picture's height. A third of the height within 0.8 s, and
         * it must stop or come back ([Detector.stallCounts] off): raising a hand and then doing something else with it is not a
         * swipe. The picture's top and bottom are not "coming into view" (edge off). It answers only when the movement was mostly
         * up and down (the sideways detectors went less than [DIAGONAL] of its distance) and inside the band.
         */
        val vert = Detector(name = "up_down", minTravel = ((tuning.upTravel ?: 350) * travel).toInt(), maxMs = ((tuning.upMs ?: 800) * time).toLong(), returnMs = 1200, gate = Gate(),
            homeMs = 0,          // a swipe down begins where a swipe up ended, so "begins where the last one ended" says nothing here
            maxChanged = body, hardMax = hard, edge = -1, stallCounts = false, minPeak = peak)
        var hands = 0; private set
        var upDowns = 0; private set

        /** Hear of every stroke the three detectors counted or turned away ([StrokeRecord]). */
        fun record(to: (StrokeRecord) -> Unit) { arm.onRecord = to; hand.onRecord = to; vert.onRecord = to }

        /** A sweep that is switched on has gone far enough and only has to end: the moment to start the pose check. */
        val waiting: Boolean get() = (tuning.arms && arm.waiting) || (tuning.hands && hand.waiting) || (tuning.upDown && vert.waiting)
        private var lastP = -1

        /** One look: as [Detector.update], plus [up] from [vertical] and the up-and-down spread from [spreadUp]. +1 / -1 = a swipe
         *  along the picture, +2 / -2 = a swipe down / up it, 0 = none. A kind of swipe switched off in [tuning] still watches (its
         *  near misses still count) but never fires. */
        fun update(ms: Long, changed: Int, p: Int, lo: Int, hi: Int, tall: Boolean, up: Int, upLo: Int = up, upHi: Int = up, wide: Boolean = false): Int {
            val a = arm.update(ms, changed, p, lo, hi, tall).takeIf { tuning.arms } ?: 0
            // outside the hand's band the look is a weak one for the hand detector: its stroke goes on, or gaps, as for a blurred look
            val inBand = up in handTop..handBottom
            val h = if (!tuning.hands) 0 else if (inBand) hand.update(ms, changed, p, lo, hi, tall) else hand.update(ms, 0, -1, -1, -1, false)
            val sideways = maxOf(arm.reach, hand.reach)
            val v = vert.update(ms, changed, up, upLo, upHi, wide)
            if (p >= 0) lastP = p
            if (a != 0) return a
            if (h != 0 && tuning.hands) { hands++; return h }
            if (v == 0 || !tuning.upDown) return 0
            if (sideways >= vert.minTravel * DIAGONAL) { vert.miss("diagonal"); return 0 }
            if (lastP in 0 until bandLo || lastP > bandHi) { vert.miss("outside"); return 0 }
            upDowns++
            return 2 * v
        }

        fun misses(): Map<String, Any> = arm.misses + ("hand" to hand.misses) + ("up_down" to vert.misses)
    }

    /** An up-or-down stroke whose sideways travel reached this share of the distance it needed is a diagonal, not a swipe. */
    const val DIAGONAL = 0.6
}
