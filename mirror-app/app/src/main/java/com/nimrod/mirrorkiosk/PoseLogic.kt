package com.nimrod.mirrorkiosk

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Gesture research (test builds only): the pure parts of the hand cursor, so they are unit-tested.
 *
 * - [sample] turns one camera frame (NV21, in memory) into the 192 x 192 RGB square MoveNet reads, turned upright and padded.
 *   The square goes into the model and is then overwritten by the next one; it is never kept, sent or shown.
 * - [Pose] is MoveNet's answer (17 body points) moved back to the upright picture.
 * - [uprightScore] says how much a pose looks like a person standing upright (used to find which way the camera is turned).
 * - [Tracker] pairs a raised hand (or an arm held straight out to the side) and turns it into a cursor position on the screen.
 * - [nextCrop] zooms the model in on the person: the square it reads is cut round them instead of the whole picture, so a person
 *   a few metres away fills it (the whole picture is looked at again whenever nobody is found).
 * - [seen] is the line the test shows: which parts of the body the camera finds right now.
 * - [Swipe] spots a quick sideways sweep of a hand (the test switches panes with it).
 */
object PoseLogic {
    const val SIZE = 192
    const val NOSE = 0; const val L_SHOULDER = 5; const val R_SHOULDER = 6
    const val L_WRIST = 9; const val R_WRIST = 10; const val L_HIP = 11; const val R_HIP = 12

    /** Size of the upright picture for a camera frame of w x h turned [rot] degrees clockwise. */
    fun upright(w: Int, h: Int, rot: Int): Pair<Int, Int> = if (rot == 90 || rot == 270) h to w else w to h

    /** Upright pixel (u, v) to camera pixel (x, y), for the frame turned [rot] degrees clockwise. */
    fun toCamera(u: Int, v: Int, w: Int, h: Int, rot: Int): Pair<Int, Int> = when (rot) {
        90 -> v to (h - 1 - u)
        180 -> (w - 1 - u) to (h - 1 - v)
        270 -> (w - 1 - v) to u
        else -> u to v
    }

    /** The square of the upright picture the model reads: [side] px wide, top-left corner at ([left], [top]). It may reach past the
     *  picture's edges; what lies outside is black. */
    data class Crop(val left: Float, val top: Float, val side: Float)

    /** The whole upright picture, the longer side fitted to the square and the shorter one padded with black (as MoveNet expects). */
    fun fullCrop(uw: Int, uh: Int): Crop { val s = max(uw, uh).toFloat(); return Crop((uw - s) / 2f, (uh - s) / 2f, s) }

    /**
     * Fill [out] (SIZE x SIZE x 3 bytes, RGB) from an NV21 frame: turned upright by [rot], then the square [crop] of it (the whole
     * picture when null) scaled to SIZE x SIZE.
     */
    fun sample(nv21: ByteArray, w: Int, h: Int, rot: Int, out: ByteArray, crop: Crop? = null) {
        val (uw, uh) = upright(w, h, rot)
        val c = crop ?: fullCrop(uw, uh)
        val step = c.side / SIZE
        var o = 0
        for (j in 0 until SIZE) {
            val v = floor(c.top + (j + 0.5f) * step).toInt()
            for (i in 0 until SIZE) {
                val u = floor(c.left + (i + 0.5f) * step).toInt()
                if (u < 0 || v < 0 || u >= uw || v >= uh) { out[o++] = 0; out[o++] = 0; out[o++] = 0; continue }
                val (x, y) = toCamera(u, v, w, h, rot)
                val yy = (nv21[y * w + x].toInt() and 0xff) - 16
                val uvAt = w * h + (y shr 1) * w + (x and 1.inv())
                val vv = (nv21.getOrElse(uvAt) { -128 }.toInt() and 0xff) - 128
                val cu = (nv21.getOrElse(uvAt + 1) { -128 }.toInt() and 0xff) - 128
                val c = 1.164 * max(0, yy)
                out[o++] = clamp(c + 1.596 * vv).toByte()
                out[o++] = clamp(c - 0.392 * cu - 0.813 * vv).toByte()
                out[o++] = clamp(c + 2.017 * cu).toByte()
            }
        }
    }

    private fun clamp(v: Double): Int = min(255, max(0, v.toInt()))

    /** 17 body points in the upright picture: u, v in pixels (0..uw, 0..uh), score 0..1. */
    class Pose(val u: FloatArray, val v: FloatArray, val score: FloatArray, val uw: Int, val uh: Int) {
        fun ok(i: Int, min: Float = 0.3f) = score[i] >= min
        fun meanScore(from: Int = 0, to: Int = 12): Float = (from..to).map { score[it] }.average().toFloat()
    }

    /** MoveNet's output (17 x [y, x, score], 0..1 of the square it read) back to the upright picture. */
    fun pose(raw: FloatArray, w: Int, h: Int, rot: Int, crop: Crop? = null): Pose {
        val (uw, uh) = upright(w, h, rot)
        val c = crop ?: fullCrop(uw, uh)
        val u = FloatArray(17); val v = FloatArray(17); val sc = FloatArray(17)
        for (k in 0 until 17) { v[k] = c.top + raw[k * 3] * c.side; u[k] = c.left + raw[k * 3 + 1] * c.side; sc[k] = raw[k * 3 + 2] }
        return Pose(u, v, sc, uw, uh)
    }

    /**
     * Where to look next: a square round the person just found, wide enough for both arms held straight out and a hand above the
     * head (about six shoulder widths), centred a little below the shoulders, eased half way from [prev] so it does not jump about.
     * Null (the whole picture) when the shoulders are not both found, so someone who walked off or moved fast is found again, or
     * when the person is so close that the square would be about as big as the picture anyway.
     */
    fun nextCrop(p: Pose?, prev: Crop?): Crop? {
        if (p == null || !p.ok(L_SHOULDER) || !p.ok(R_SHOULDER)) return null
        val full = fullCrop(p.uw, p.uh)
        val width = max(8f, abs(p.u[L_SHOULDER] - p.u[R_SHOULDER]))
        var side = width * 6.2f
        val pts = (0 until 17).filter { p.score[it] >= 0.3f }
        if (pts.isNotEmpty()) side = max(side, 1.25f * max(pts.maxOf { p.u[it] } - pts.minOf { p.u[it] }, pts.maxOf { p.v[it] } - pts.minOf { p.v[it] }))
        side = max(side, full.side * 0.2f)                  // never zoom in further than a fifth of the picture
        if (side >= full.side * 0.95f) return null
        val cx = (p.u[L_SHOULDER] + p.u[R_SHOULDER]) / 2; val cy = (p.v[L_SHOULDER] + p.v[R_SHOULDER]) / 2 + width * 0.4f
        val next = Crop(cx - side / 2, cy - side / 2, side)
        if (prev == null) return next
        return Crop((prev.left + next.left) / 2, (prev.top + next.top) / 2, (prev.side + next.side) / 2)
    }

    /** How much of the picture's width the shoulders take (0..1): a rough "how far away", as the camera has no depth. -1 = not seen. */
    fun shoulderShare(p: Pose?): Float =
        if (p == null || !p.ok(L_SHOULDER) || !p.ok(R_SHOULDER)) -1f else abs(p.u[L_SHOULDER] - p.u[R_SHOULDER]) / p.uw

    // ---------------------------------------------------------------- the pose check for swipes (PoseCheck.kt)

    /** Both shoulders as one look found them: how wide apart ([widthPm]) and where their middle is ([centrePm]), in thousandths of
     *  the upright picture's width. */
    data class Shoulders(val widthPm: Int, val centrePm: Int,
                         /** Where the head is up and down the picture (the highest of nose, eyes and ears that was found), thousandths
                          *  of its height from the top; -1 = not found. Gesture setup keeps it as the head line (PresenceZone). */
                         val headPm: Int = -1)

    /** The shoulders in [p], or null when either was not found surely enough. */
    fun shoulders(p: Pose?): Shoulders? {
        if (p == null || !p.ok(L_SHOULDER) || !p.ok(R_SHOULDER) || p.uw <= 0) return null
        val head = (NOSE..4).filter { p.ok(it) }.minOfOrNull { p.v[it] }
        return Shoulders(Math.round(abs(p.u[L_SHOULDER] - p.u[R_SHOULDER]) * 1000 / p.uw),
            Math.round((p.u[L_SHOULDER] + p.u[R_SHOULDER]) * 500 / p.uw),
            if (head == null || p.uh <= 0) -1 else Math.round(head * 1000 / p.uh).coerceIn(0, 1000))
    }

    /** A hand raised to the top of the head (gesture setup's "keep it"): a wrist the model is sure of, at or above the nose, or,
     *  with no nose found, a shoulder width above the shoulders. */
    fun handOnHead(p: Pose?): Boolean {
        if (p == null || !p.ok(L_SHOULDER) || !p.ok(R_SHOULDER)) return false
        val shoulders = (p.v[L_SHOULDER] + p.v[R_SHOULDER]) / 2
        val line = if (p.ok(NOSE)) p.v[NOSE] else shoulders - abs(p.u[L_SHOULDER] - p.u[R_SHOULDER])
        return listOf(L_WRIST, R_WRIST).any { p.ok(it) && p.v[it] <= line }
    }

    /** The lines of the stick figure gesture setup draws: pairs of body points (MoveNet's order). */
    val BONES = listOf(5 to 6, 5 to 7, 7 to 9, 6 to 8, 8 to 10, 5 to 11, 6 to 12, 11 to 12, 11 to 13, 13 to 15, 12 to 14, 14 to 16)

    // ---------------------------------------------------------------- where to stand, and the areas a person marks (owner, Dec 2)

    /** What gesture setup tells the person about where they stand in the camera's view. */
    enum class Place { NOT_SEEN, STEP_BACK, STEP_CLOSER, TOWARDS_PICTURE_LEFT, TOWARDS_PICTURE_RIGHT, GOOD }

    /**
     * Is this a good place to teach from? The shoulders must both be in view and not fill it ([s] wider than 650 of 1000, or the
     * head cut off at the top: step back), not be tiny (under 120: step closer), and sit near the middle (within 130 of it).
     */
    fun place(s: Shoulders?): Place = when {
        s == null -> Place.NOT_SEEN
        s.widthPm > 650 || s.headPm in 0..20 -> Place.STEP_BACK
        s.widthPm < 120 -> Place.STEP_CLOSER
        s.centrePm < 370 -> Place.TOWARDS_PICTURE_RIGHT
        s.centrePm > 630 -> Place.TOWARDS_PICTURE_LEFT
        else -> Place.GOOD
    }

    /**
     * The swipe area from where the person stood at its two side edges ([a] and [b], either order): where a sweep may BEGIN (the
     * hand reaches a shoulder width past the person's middle) and where the pose check wants the person's middle (the two marks,
     * with a little slack). Both as low..high along the picture's width, 0..1000.
     */
    fun swipeArea(a: Shoulders, b: Shoulders): Pair<IntRange, IntRange> {
        val lo = min(a.centrePm, b.centrePm); val hi = max(a.centrePm, b.centrePm)
        val reach = max(a.widthPm, b.widthPm)
        return (max(0, lo - reach)..min(1000, hi + reach)) to (max(0, lo - 60)..min(1000, hi + 60))
    }

    /** The narrowest shoulders that still count, from where the person stood at the back of the swipe area (a tenth of slack). */
    fun farShoulders(back: Shoulders): Int = max(40, back.widthPm * 9 / 10)

    /**
     * Presence's side margins from where the person stood at the two side edges of where they should still be noticed: what lies
     * beyond their outer shoulder is left out. Per cent of the picture from its left and from its right, 0..[PresenceZone.MAX].
     */
    fun presenceMargins(a: Shoulders, b: Shoulders): Pair<Int, Int> {
        val left = if (a.centrePm <= b.centrePm) a else b; val right = if (a.centrePm <= b.centrePm) b else a
        return ((left.centrePm - left.widthPm / 2) / 10).coerceIn(0, PresenceZone.MAX) to
            ((1000 - right.centrePm - right.widthPm / 2) / 10).coerceIn(0, PresenceZone.MAX)
    }

    enum class Standing { OK, NO_PERSON, TOO_FAR, OFF_CENTRE }

    /** Someone may stand this much further back than when gesture setup measured them: their shoulders then look this share as wide. */
    const val FAR_SHARE = 0.6f
    /** With no measurement: shoulders an eighth of the picture wide, about two to three metres from the tested mirror (an estimate). */
    const val DEFAULT_SHOULDERS_PM = 125

    /** The narrowest shoulders (thousandths of the picture's width) that still count as "at the mirror", from what setup measured. */
    fun minShoulders(trainedPm: Int): Int = if (trainedPm > 0) max(40, (trainedPm * FAR_SHARE).toInt()) else DEFAULT_SHOULDERS_PM

    /**
     * Is someone standing at the mirror? Shoulders found, at least [minPm] wide, their middle between [bandLo] and [bandHi] (the
     * gesture zone). A person walking past is side-on, so their shoulders are narrow however near they are: "too far" covers both.
     */
    fun standing(s: Shoulders?, minPm: Int, bandLo: Int, bandHi: Int): Standing = when {
        s == null -> Standing.NO_PERSON
        s.widthPm < minPm -> Standing.TOO_FAR
        s.centrePm < bandLo || s.centrePm > bandHi -> Standing.OFF_CENTRE
        else -> Standing.OK
    }

    /**
     * Swipes are ARMED by a person standing still (research report, Dec 2: the most reliable way to keep walkers out). Fed the
     * body-outline model's looks, about one a second while something moves and every two seconds while someone stands there:
     * two looks [minGapMs]..[maxGapMs] apart that both find a person in the swipe area, at the same place and the same size, arm
     * it for [holdMs]. Someone walking through is never at the same place twice. A sweep then counts only while armed, and only
     * if the look taken during it still finds the shoulders where they were ([still]): an arm moved, not a body.
     */
    class Arming(val minGapMs: Long = 400, val maxGapMs: Long = 2500, val holdMs: Long = 4500) {
        private var prev: Shoulders? = null; private var prevMs = 0L
        var where: Shoulders? = null; private set
        private var armedMs = Long.MIN_VALUE / 2

        /** The same person at the same place: middle within a quarter of the shoulders' width (at least 40), width within a quarter. */
        fun same(a: Shoulders, b: Shoulders): Boolean =
            abs(a.centrePm - b.centrePm) <= max(40, a.widthPm / 4) && abs(a.widthPm - b.widthPm) <= max(30, a.widthPm / 4)

        /** One look at [ms]: [s] as found (null = nobody), judged against the swipe area ([minPm] wide, middle in [lo]..[hi]). */
        fun look(ms: Long, s: Shoulders?, minPm: Int, lo: Int, hi: Int) {
            if (s == null || standing(s, minPm, lo, hi) != Standing.OK) { prev = null; return }
            val p = prev
            if (p != null && ms - prevMs in minGapMs..maxGapMs && same(p, s)) { where = s; armedMs = ms }
            if (p == null || ms - prevMs >= minGapMs || !same(p, s)) { prev = s; prevMs = ms }
        }

        fun armed(ms: Long): Boolean = where != null && ms - armedMs <= holdMs

        /** The shoulders are where they were when it armed: what moved was an arm. */
        fun still(s: Shoulders?): Boolean = s != null && where?.let { same(it, s) } == true

        fun reset() { prev = null; where = null; armedMs = Long.MIN_VALUE / 2 }
    }

    /** The middle one of [values] (the lower middle of an even count), or null when there are none. */
    fun median(values: List<Int>): Int? = values.sorted().let { if (it.isEmpty()) null else it[(it.size - 1) / 2] }

    /** The test's line of what the camera finds right now (the person's own left and right). */
    fun seen(p: Pose?): String {
        if (p == null) return "No picture from the camera"
        val head = p.ok(NOSE); val shoulders = p.ok(L_SHOULDER) && p.ok(R_SHOULDER)
        val lh = p.ok(L_WRIST); val rh = p.ok(R_WRIST)
        if (!head && !shoulders && !lh && !rh) return "I can't see anyone"
        fun m(b: Boolean) = if (b) "\u2713" else "\u2717"
        return "Head ${m(head)}   Shoulders ${m(shoulders)}   Left hand ${m(lh)}   Right hand ${m(rh)}"
    }

    /** How far a wrist is above its shoulders, in shoulder widths (negative = below); null when the wrist or shoulders are not found. */
    fun wristUp(p: Pose?, wrist: Int): Float? {
        if (p == null || !p.ok(wrist) || !p.ok(L_SHOULDER) || !p.ok(R_SHOULDER)) return null
        val width = max(20f, abs(p.u[L_SHOULDER] - p.u[R_SHOULDER]))
        return (min(p.v[L_SHOULDER], p.v[R_SHOULDER]) - p.v[wrist]) / width
    }

    /**
     * How much this looks like a person standing upright: the mean score of head, arms and hips, plus a bonus when the nose is above
     * the shoulders and the shoulders above the hips (v grows downwards). An upside-down or sideways picture scores low.
     */
    fun uprightScore(p: Pose): Float {
        var s = p.meanScore()
        val sh = (p.v[L_SHOULDER] + p.v[R_SHOULDER]) / 2; val hip = (p.v[L_HIP] + p.v[R_HIP]) / 2
        if (p.ok(NOSE, 0.2f) && p.ok(L_SHOULDER, 0.2f) && p.ok(R_SHOULDER, 0.2f)) s += if (p.v[NOSE] < sh) 0.15f else -0.15f
        if (p.ok(L_HIP, 0.2f) && p.ok(R_HIP, 0.2f) && p.ok(L_SHOULDER, 0.2f)) s += if (sh < hip) 0.15f else -0.15f
        return s
    }

    /** A wrist clearly above both shoulders (and above the nose when it is seen): the hand that is up, or -1. */
    fun raisedWrist(p: Pose): Int {
        if (!p.ok(L_SHOULDER) || !p.ok(R_SHOULDER)) return -1
        val sh = min(p.v[L_SHOULDER], p.v[R_SHOULDER])
        val width = max(20f, abs(p.u[L_SHOULDER] - p.u[R_SHOULDER]))
        var best = -1; var bestV = Float.MAX_VALUE
        for (wr in intArrayOf(L_WRIST, R_WRIST)) {
            if (!p.ok(wr)) continue
            if (p.v[wr] < sh - 0.4f * width && p.v[wr] < bestV) { best = wr; bestV = p.v[wr] }
        }
        return best
    }

    /**
     * An arm held straight out to the side: the wrist well out past its own shoulder (more than 1.1 shoulder widths further out) and
     * about level with it (within 0.7 widths). The wrist that is out, or -1. Works the same on a mirrored picture.
     */
    fun outWrist(p: Pose): Int {
        if (!p.ok(L_SHOULDER) || !p.ok(R_SHOULDER)) return -1
        val mid = (p.u[L_SHOULDER] + p.u[R_SHOULDER]) / 2
        val width = max(20f, abs(p.u[L_SHOULDER] - p.u[R_SHOULDER]))
        for ((wr, sh) in listOf(L_WRIST to L_SHOULDER, R_WRIST to R_SHOULDER)) {
            if (!p.ok(wr)) continue
            val dir = if (p.u[sh] >= mid) 1f else -1f
            val out = (p.u[wr] - mid) * dir; val shOut = (p.u[sh] - mid) * dir
            if (out > shOut + 1.1f * width && abs(p.v[wr] - p.v[sh]) < 0.7f * width) return wr
        }
        return -1
    }

    /** Pairing: (wrist, 1) = a hand raised above the head, (wrist, 2) = an arm straight out to the side, (-1, 0) = neither. */
    fun pairingWrist(p: Pose): Pair<Int, Int> {
        val up = raisedWrist(p)
        if (up >= 0) return up to 1
        val out = outWrist(p)
        return if (out >= 0) out to 2 else -1 to 0
    }

    /** The shoulder on the same side as a wrist. */
    fun shoulderOf(wrist: Int): Int = if (wrist == L_WRIST) L_SHOULDER else R_SHOULDER

    /** Which way "away from the body" is for that shoulder, in picture u: +1 or -1 (from where it sits against the other shoulder). */
    fun outwardOf(p: Pose, shoulder: Int): Float {
        val other = if (shoulder == L_SHOULDER) R_SHOULDER else L_SHOULDER
        return if (p.u[shoulder] >= p.u[other]) 1f else -1f
    }

    /** The reach box, in shoulder widths, kept small so a hand (not the whole arm) covers the screen: centred [REACH_OUT] out
     *  from the paired arm's shoulder (where a hand rests when held up) and [REACH_MID] above the shoulder line; [REACH_HALF_W]
     *  either side and [REACH_HALF_H] up and down. [EDGE_K]: how much faster the dot moves near the edges than in the middle. */
    const val REACH_OUT = 0.5f; const val REACH_MID = 0.1f; const val REACH_HALF_W = 0.85f; const val REACH_HALF_H = 1.0f
    const val EDGE_K = 1.5f

    /** Speed-up toward the edges: -1..1 in, -1..1 out; gentle in the middle (fine pointing), quick toward the edges. */
    fun edgeCurve(d: Float): Float { val c = min(1f, max(-1f, d)); return c * (1 + EDGE_K * c * c) / (1 + EDGE_K) }

    /**
     * Where a wrist at (u, v) puts the dot (0..1 both ways, as the person sees the screen), from the paired arm's shoulder at
     * ([shU], [shV]), the shoulder width [w] and which way is [outward] in the picture. [mirrored]: the picture already looks like
     * a mirror, so the person's right is the picture's right. Beyond the box the dot stays at the edge.
     */
    fun reach(u: Float, v: Float, shU: Float, shV: Float, w: Float, outward: Float, mirrored: Boolean): Pair<Double, Double> {
        val cx = shU + outward * REACH_OUT * w; val cy = shV - REACH_MID * w
        val dPic = (u - cx) / (REACH_HALF_W * w)                                 // -1..1 left to right in the picture
        val dx = if (mirrored) dPic else -dPic                                   // a normal camera: the person's right is the picture's left
        val dy = (v - cy) / (REACH_HALF_H * w)
        return (0.5 + 0.5 * edgeCurve(dx)) to (0.5 + 0.5 * edgeCurve(dy))
    }

    /**
     * A swipe: a quick sideways sweep of either hand ([minTravel] shoulder widths within [windowMs]) between the head and the waist,
     * while the body stays put (the shoulders move less than [bodyStill] widths, so walking past is not a swipe). Then quiet for
     * [cooldownMs]. Works paired or not. [mirrored] as for [Tracker].
     */
    class Swipe(var mirrored: Boolean, val windowMs: Long = 600, val minTravel: Float = 1.3f, val bodyStill: Float = 0.35f,
                val cooldownMs: Long = 1500) {
        private class Look(val ms: Long, val u: FloatArray, val ok: BooleanArray, val mid: Float)
        private val hist = ArrayDeque<Look>()
        private var quietUntil = 0L
        var swipes = 0; private set

        /** Feed one look: +1 = swept to the person's right, -1 = to their left, 0 = no swipe. */
        fun update(p: Pose?, ms: Long): Int {
            if (p == null || !p.ok(L_SHOULDER) || !p.ok(R_SHOULDER)) { hist.clear(); return 0 }
            val w = max(20f, abs(p.u[L_SHOULDER] - p.u[R_SHOULDER])); val mid = (p.u[L_SHOULDER] + p.u[R_SHOULDER]) / 2
            val shV = (p.v[L_SHOULDER] + p.v[R_SHOULDER]) / 2
            val ok = BooleanArray(2) { i -> val wr = if (i == 0) L_WRIST else R_WRIST; p.ok(wr) && p.v[wr] > shV - 1.6f * w && p.v[wr] < shV + 1.6f * w }
            val now = Look(ms, floatArrayOf(p.u[L_WRIST], p.u[R_WRIST]), ok, mid)
            while (hist.isNotEmpty() && ms - hist.first().ms > windowMs) hist.removeFirst()
            hist.addLast(now)
            if (ms < quietUntil) return 0
            for (old in hist) {
                if (old === now) break
                if (abs(now.mid - old.mid) > bodyStill * w) continue
                for (i in 0..1) {
                    if (!old.ok[i] || !now.ok[i]) continue
                    val du = now.u[i] - old.u[i]
                    if (abs(du) >= minTravel * w) {
                        hist.clear(); quietUntil = ms + cooldownMs; swipes++
                        val pictureDir = if (du > 0) 1 else -1
                        return if (mirrored) pictureDir else -pictureDir
                    }
                }
            }
            return 0
        }
    }

    /** For the camera check: which side of the body the raised wrist is on, in picture terms (-1 = picture left, 1 = right, 0 = none). */
    fun raisedSide(p: Pose): Int {
        val wr = raisedWrist(p)
        if (wr < 0) return 0
        val mid = (p.u[L_SHOULDER] + p.u[R_SHOULDER]) / 2
        return if (p.u[wr] < mid) -1 else 1
    }

    /** The 1-euro filter (Casiez et al.): smooth when the hand is slow, quick to follow when it moves fast. */
    class OneEuro(private val minCutoff: Double = 1.2, private val beta: Double = 4.0, private val dCutoff: Double = 1.0) {
        private var x: Double? = null; private var dx = 0.0; private var lastMs = 0L
        private fun alpha(cutoff: Double, dt: Double) = 1.0 / (1.0 + 1.0 / (2 * Math.PI * cutoff * dt))
        fun reset() { x = null; dx = 0.0 }
        fun filter(value: Double, ms: Long): Double {
            val prev = x
            if (prev == null) { x = value; lastMs = ms; return value }
            val dt = max(0.001, (ms - lastMs) / 1000.0); lastMs = ms
            val ad = alpha(dCutoff, dt)
            dx = ad * ((value - prev) / dt) + (1 - ad) * dx
            val a = alpha(minCutoff + beta * abs(dx), dt)
            val out = a * value + (1 - a) * prev
            x = out
            return out
        }
    }

    /**
     * Pairing and the cursor. Hold a hand up above your shoulders, or an arm straight out to the side, for [pairMs] and that hand is
     * paired. The dot then shows where that hand is in a reach box round your body (see [reach]): hand up above your head = the top
     * of the screen, arm down by your waist = the bottom, out to your side = that side. (The first version moved the dot from the
     * middle of the screen relative to where the hand was when it paired; paired with the hand up, only the bottom half could be
     * reached.) The box follows your shoulders, so stepping sideways does not throw it off. [mirrored] = the upright camera picture
     * already looks like a mirror (your right hand on the picture's right). Screen positions are 0..1 as the person sees the screen
     * (sx grows to their right, sy downwards).
     *
     * Keeping it steady (the first mirror run bounced: a moving wrist was often found with low confidence, and those readings moved
     * the dot too): only a reading the model is fairly sure of ([moveMin]) moves the dot, a weaker one leaves it where it is; a leap
     * of more than [jumpMax] of the screen in one look waits for the next look to agree before the dot follows; and the dot is
     * smoothed ([OneEuro] with [smoothCutoff] / [smoothBeta]). No sure reading for [lostMs] = unpaired.
     */
    class Tracker(var mirrored: Boolean, val pairMs: Long = 700, val lostMs: Long = 6000,
                  val moveMin: Float = 0.35f, val jumpMax: Double = 0.2, smoothCutoff: Double = 0.7, smoothBeta: Double = 2.0) {
        enum class State { WAITING, PAIRING, PAIRED }
        var state = State.WAITING; private set
        var wrist = -1; private set
        var sx = 0.5; private set
        var sy = 0.5; private set
        var progress = 0.0; private set          // 0..1 while a raised hand is being held to pair
        var pairs = 0; private set
        var losses = 0; private set
        var kind = 0; private set                // how it was paired: 1 raised, 2 arm out (pairingWrist)
        var used = 0; private set                // the last look, while paired: 1 moved the dot, 0 held it (weak or none), 2 a leap waiting
        private var since = 0L
        var lastSeen = 0L; private set           // the last sure reading of the paired hand
        private var holdUntil = 0L; private var snap = false
        private var refU = 0f; private var refV = 0f; private var refW = 40f   // the paired arm's shoulder and the shoulder width, eased
        private var rawX = 0.5; private var rawY = 0.5          // the last reading the dot followed, before smoothing
        private var pending: Pair<Double, Double>? = null       // a leap seen once, waiting for the next look
        private val fx = OneEuro(smoothCutoff, smoothBeta); private val fy = OneEuro(smoothCutoff, smoothBeta)

        /** Feed one pose (null = nobody seen). Returns true when the state changed. */
        fun update(p: Pose?, ms: Long): Boolean {
            val before = state
            when (state) {
                State.WAITING, State.PAIRING -> {
                    val (wr, how) = if (p == null) -1 to 0 else pairingWrist(p)
                    if (wr < 0) { state = State.WAITING; progress = 0.0 }
                    else {
                        if (state == State.WAITING || wr != wrist) { state = State.PAIRING; wrist = wr; since = ms; kind = how }
                        progress = min(1.0, (ms - since).toDouble() / pairMs)
                        sx = 0.5; sy = 0.5
                        if (ms - since >= pairMs) {
                            state = State.PAIRED; pairs++; lastSeen = ms
                            val sh = shoulderOf(wr)
                            refU = p!!.u[sh]; refV = (p.v[L_SHOULDER] + p.v[R_SHOULDER]) / 2
                            refW = max(20f, abs(p.u[L_SHOULDER] - p.u[R_SHOULDER]))
                            val (x0, y0) = reach(p.u[wr], p.v[wr], refU, refV, refW, outwardOf(p, sh), mirrored)
                            fx.reset(); fy.reset(); sx = fx.filter(x0, ms); sy = fy.filter(y0, ms)
                            rawX = x0; rawY = y0; pending = null
                        }
                    }
                }
                State.PAIRED -> {
                    used = 0
                    if (p != null && p.ok(wrist, moveMin) && ms < holdUntil) {
                        lastSeen = ms                                            // still there, but the dot stays put (a swipe just happened)
                    } else if (p != null && p.ok(wrist, moveMin)) {
                        lastSeen = ms
                        val sh = shoulderOf(wrist)
                        if (p.ok(L_SHOULDER) && p.ok(R_SHOULDER)) {             // follow the person, slowly (shoulders wobble too)
                            refU += (p.u[sh] - refU) * 0.25f; refV += ((p.v[L_SHOULDER] + p.v[R_SHOULDER]) / 2 - refV) * 0.25f
                            refW += (max(20f, abs(p.u[L_SHOULDER] - p.u[R_SHOULDER])) - refW) * 0.25f
                        }
                        val (tx, ty) = reach(p.u[wrist], p.v[wrist], refU, refV, refW, outwardOf(p, sh), mirrored)
                        val pend = pending
                        if (snap) { snap = false; rawX = tx; rawY = ty }        // after a hold: start again from where the hand is
                        if (hypot(tx - rawX, ty - rawY) > jumpMax && (pend == null || hypot(tx - pend.first, ty - pend.second) > jumpMax / 2)) {
                            pending = tx to ty; used = 2                 // a leap: wait for the next look to agree
                        } else {
                            pending = null; rawX = tx; rawY = ty; used = 1
                            sx = fx.filter(tx, ms); sy = fy.filter(ty, ms)
                        }
                    } else if (ms - lastSeen >= lostMs) {
                        state = State.WAITING; wrist = -1; progress = 0.0; losses++
                    }
                }
            }
            return state != before
        }

        /** Keep the dot where it is until [untilMs] (a swipe's sweep should not drag it), then follow the hand from where it is then. */
        fun hold(untilMs: Long) { holdUntil = untilMs; pending = null; snap = true }
    }
}
