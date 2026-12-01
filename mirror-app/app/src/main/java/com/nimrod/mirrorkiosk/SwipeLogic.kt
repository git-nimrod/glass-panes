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
    )

    /** How far a sweep must go for each sensitivity, as a share of the normal distance (the time allowed changes the other way). */
    val SENSITIVITY = mapOf("low" to 1.25, "normal" to 1.0, "high" to 0.8)

    /** The camera turns [sideways] knows: how the picture is turned from upright. */
    val ROTATIONS = setOf(0, 90, 180, 270)

    /** The last swipe, shared by the arm and hand detectors: a sweep both see counts once, and the arm coming back counts for neither. */
    class Gate { var dir = 0; var ms = Long.MIN_VALUE / 2 }

    class Detector(
        val minLooks: Int = 3, val minChanged: Int = 5, val maxChanged: Int = 100, val hardMax: Int = 320,
        val minTravel: Int = 350, val maxMs: Long = 1500, val returnMs: Long = 900, val repeatMs: Long = 600,
        val gapMs: Long = 300, val turnBack: Int = 80, val gate: Gate = Gate(),
        /** A sweep counts only after the picture was quiet (fewer than [busyMin] changed squares) for [settleMs] before it began:
         *  someone stands, then sweeps. A person walking past moves the whole time, so it never settles (owner, Nov 29). */
        val settleMs: Long = 700, val busyMin: Int = 5,
    ) {
        private var active = false
        private var looks = 0; private var startMs = 0L; private var lastMs = 0L
        private var startPos = 0.0; private var pos = 0.0; private var far = 0.0
        private var startLo = 0; private var startHi = 0; private var lead = 0
        private var dir = 0; private var fired = false; private var best = 0
        private var lastBusyMs = Long.MIN_VALUE / 2; private var busyBeforeStart = Long.MIN_VALUE / 2

        /** Strokes that went some way (half of [minTravel]) but did not count, by reason: short, slow, few looks, return, repeat. */
        val misses = linkedMapOf("short" to 0, "slow" to 0, "few_looks" to 0, "arm_back" to 0, "same_sweep" to 0, "body" to 0, "moving" to 0)

        private fun begin(ms: Long, p: Double, lo: Int, hi: Int) {
            active = true; looks = 1; startMs = ms; lastMs = ms; startPos = p; pos = p; far = p; busyBeforeStart = lastBusyMs
            startLo = lo; startHi = hi; lead = 0; dir = 0; fired = false; best = 0
        }

        /** A stroke ends: if it went some way without firing, say why. */
        private fun end() {
            if (active && !fired && dir != 0 && best >= minTravel / 2) {
                val why = when {
                    best < minTravel -> "short"
                    lastMs - startMs > maxMs -> "slow"
                    else -> "few_looks"
                }
                misses[why] = (misses[why] ?: 0) + 1
            }
            active = false
        }

        /** The old call (centre only): [lo] and [hi] are the centre too, never tall. */
        fun update(ms: Long, changed: Int, pos: Int): Int = update(ms, changed, pos, pos, pos, false)

        /**
         * Feed one look: [changed] squares, their centre [p] and spread [lo]..[hi] along the sideways line (0..1000, [sideways] and
         * [spread]), [tall] when they span nearly the person's height. +1 / -1 = a swipe along the picture, 0 = none.
         */
        fun update(ms: Long, changed: Int, p: Int, lo: Int, hi: Int, tall: Boolean): Int =
            look(ms, changed, p, lo, hi, tall).also { if (changed >= busyMin) lastBusyMs = ms }

        private fun look(ms: Long, changed: Int, p: Int, lo: Int, hi: Int, tall: Boolean): Int {
            if (active && ms - lastMs > gapMs) end()
            if (changed > hardMax || (changed > maxChanged && tall)) {          // a body walking past (or the whole room changing)
                if (active && best >= minTravel / 2) misses["body"] = (misses["body"] ?: 0) + 1
                active = false; return 0
            }
            if (p < 0 || changed < minChanged) return 0                         // a weak look: the stroke goes on, unless it gaps
            if (!active) { begin(ms, p.toDouble(), lo, hi); return 0 }

            pos = pos * 0.4 + p * 0.6                                           // smoothed: one jumpy look moves it only partly
            if (dir == 0) {
                if (abs(pos - startPos) >= 30) { dir = if (pos > startPos) 1 else -1; far = pos }
            } else {
                if ((pos - far) * dir > 0) far = pos
                if ((pos - far) * dir < -turnBack) {                            // turned round: a new stroke starts where this one got to
                    val farNow = far; val ms0 = lastMs
                    end()
                    begin(ms0, farNow, lo, hi); dir = -dir; far = pos
                }
            }
            looks++; lastMs = ms
            if (dir == 0) return 0
            // the leading edge: the hand's side of the changes, from where that side started
            lead = maxOf(lead, if (dir > 0) hi - startHi else startLo - lo)
            val travel = maxOf(((far - startPos) * dir).toInt(), lead)
            best = maxOf(best, travel)
            if (fired || looks < minLooks || ms - startMs > maxMs || travel < minTravel) return 0
            fired = true
            if (dir == -gate.dir && startMs - gate.ms <= returnMs) { misses["arm_back"] = (misses["arm_back"] ?: 0) + 1; return 0 }
            if (dir == gate.dir && ms - gate.ms <= repeatMs) { misses["same_sweep"] = (misses["same_sweep"] ?: 0) + 1; return 0 }
            if (startMs - busyBeforeStart < settleMs) { misses["moving"] = (misses["moving"] ?: 0) + 1; return 0 }
            gate.dir = dir; gate.ms = ms
            return dir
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
        val arm = Detector(minTravel = ((tuning.armTravel ?: 350) * travel).toInt(), maxMs = armMs, gate = gate)
        val hand = Detector(minLooks = 3, minChanged = 2, maxChanged = 40, hardMax = 60, minTravel = ((tuning.handTravel ?: 200) * travel).toInt(),
            maxMs = ((tuning.handMs ?: 800) * time).toLong(), repeatMs = 900, turnBack = 60,
            gate = if (tuning.hands) gate else Gate())       // switched off, it still counts near misses but must not block an arm sweep
        var hands = 0; private set

        /** One look: as [Detector.update], plus [up] from [vertical]. +1 / -1 = a swipe along the picture, 0 = none. A kind of
         *  swipe switched off in [tuning] still watches (its near misses still count) but never fires. */
        fun update(ms: Long, changed: Int, p: Int, lo: Int, hi: Int, tall: Boolean, up: Int): Int {
            val a = arm.update(ms, changed, p, lo, hi, tall).takeIf { tuning.arms } ?: 0
            // outside the hand's band the look is a weak one for the hand detector: its stroke goes on, or gaps, as for a blurred look
            val inBand = up in handTop..handBottom
            val h = if (inBand) hand.update(ms, changed, p, lo, hi, tall) else hand.update(ms, 0, -1, -1, -1, false)
            if (a != 0) return a
            if (h == 0 || !tuning.hands) return 0
            hands++
            return h
        }

        fun misses(): Map<String, Any> = arm.misses + ("hand" to hand.misses)
    }
}
