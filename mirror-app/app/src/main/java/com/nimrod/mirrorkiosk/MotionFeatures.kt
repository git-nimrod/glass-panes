package com.nimrod.mirrorkiosk

import kotlin.math.abs

/**
 * Gesture research (test builds only): turns one camera look into a handful of motion numbers. Pure, so it is unit-tested.
 *
 * The picture's brightness (the Y plane the camera hands over) is squashed into a 32 x 24 grid in memory, compared with the grid
 * from the look before, and only these come out: how many squares changed, where the changed squares sit on average and how far
 * they spread, the whole-room brightness shift, and how many changed squares are in the top half. The grid itself never leaves
 * this object, so nothing that could be turned back into a picture is kept or sent.
 */
object MotionFeatures {
    const val GW = 32
    const val GH = 24

    /** One look compared with the one before. Positions are grid squares (x 0-31, y 0-23); centre in thousandths (-1 = nothing moved). */
    data class Look(
        val changed: Int, val cx: Int, val cy: Int,
        val minX: Int, val maxX: Int, val minY: Int, val maxY: Int,
        val shift: Int, val upper: Int,
        /** How much a square moves when nothing happens: the mean change left over after the shift, in tenths of a brightness
         *  step, over the squares that did NOT count as changed. The camera's own noise in this light. */
        val noise: Int = 0,
    ) {
        fun row(tMs: Int, segment: Int): IntArray = intArrayOf(tMs, segment, changed, cx, cy, minX, maxX, minY, maxY, shift, upper)
    }

    /** Average brightness of each grid square, reading every second pixel of every second row (the same sampling presence uses). */
    fun grid(y: ByteArray, w: Int, h: Int, gw: Int = GW, gh: Int = GH): IntArray {
        val out = IntArray(gw * gh)
        val sx = w / gw; val sy = h / gh
        if (sx < 1 || sy < 1 || y.size < w * h) return out
        for (gy in 0 until gh) for (gx in 0 until gw) {
            var sum = 0; var n = 0
            var yy = gy * sy
            while (yy < (gy + 1) * sy) {
                var x = gx * sx
                while (x < (gx + 1) * sx) { sum += y[yy * w + x].toInt() and 0xff; n++; x += 2 }
                yy += 2
            }
            out[gy * gw + gx] = if (n > 0) sum / n else 0
        }
        return out
    }

    /**
     * Compare two grids. The whole room getting brighter or darker (a lamp, a cloud, the screen itself lighting up) moves every square
     * by the same amount, so that shift is taken out first; a square counts as changed when it moved more than [thr] beyond it.
     */
    fun compare(prev: IntArray, cur: IntArray, thr: Int, gw: Int = GW, gh: Int = GH, mask: BooleanArray? = null): Look {
        var shift = 0
        for (i in cur.indices) shift += cur[i] - prev[i]
        shift /= maxOf(1, cur.size)
        var changed = 0; var sx = 0L; var sy = 0L; var upper = 0
        var quietSum = 0L; var quietN = 0
        var minX = gw; var maxX = -1; var minY = gh; var maxY = -1
        for (gy in 0 until gh) for (gx in 0 until gw) {
            val i = gy * gw + gx
            if (mask != null && !mask[i]) continue                  // outside the zone (PresenceZone): not looked at
            val moved = abs(cur[i] - prev[i] - shift)
            if (moved <= thr) { quietSum += moved; quietN++; continue }
            changed++; sx += gx; sy += gy
            if (gy < gh / 2) upper++
            if (gx < minX) minX = gx; if (gx > maxX) maxX = gx
            if (gy < minY) minY = gy; if (gy > maxY) maxY = gy
        }
        val noise = if (quietN > 0) (quietSum * 10 / quietN).toInt() else 0
        if (changed == 0) return Look(0, -1, -1, -1, -1, -1, -1, shift, 0, noise)
        // centre of the changed squares, 0-1000 across the grid (square centres, so one square at x = 0 is 1000 * 0.5 / gw)
        val cx = ((sx * 2 + changed) * 1000 / (2L * changed * gw)).toInt()
        val cy = ((sy * 2 + changed) * 1000 / (2L * changed * gh)).toInt()
        return Look(changed, cx, cy, minX, maxX, minY, maxY, shift, upper, noise)
    }

    /** "cpu  user nice system idle iowait irq softirq ..." from /proc/stat: (busy ticks, total ticks), or null if it does not parse. */
    fun cpuTicks(line: String): Pair<Long, Long>? {
        val p = line.trim().split(Regex("\\s+"))
        if (p.size < 5 || p[0] != "cpu") return null
        val v = p.drop(1).take(8).map { it.toLongOrNull() ?: return null }
        val total = v.sum()
        val idle = v[3] + (v.getOrNull(4) ?: 0L)          // idle + iowait
        return (total - idle) to total
    }

    /** utime + stime (clock ticks) from /proc/<pid>/stat; the name in brackets may hold spaces, so count fields after the ")". */
    fun processTicks(stat: String): Long? {
        val after = stat.substringAfterLast(')', "").trim().split(Regex("\\s+"))
        // after ")" the fields start at 3 (state); utime is field 14 and stime 15, i.e. index 11 and 12 here
        val u = after.getOrNull(11)?.toLongOrNull() ?: return null
        val s = after.getOrNull(12)?.toLongOrNull() ?: return null
        return u + s
    }
}
