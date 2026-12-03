package com.nimrod.mirrorkiosk

/**
 * Runs recorded looks through the swipe detector again (research report, Dec 2: "replay them in JVM tests", so a rule change is
 * measured before it reaches a mirror). Pure.
 *
 * The rows are the mirror's own black box (GET /gesture/looks, [Gestures.LOOK_COLUMNS]): exactly what SwipeLogic.Swipes.update was
 * given, look by look. They are numbers, never a picture, so a recording can be kept beside the tests. What a replay cannot show is
 * the pose check, which looks at the camera's picture: a replay answers "what would the motion rules have done".
 */
object SwipeReplay {
    /** A swipe a replay found: when (the row's t_ms) and which way (+1 / -1 along the picture, +2 / -2 down / up). */
    data class Event(val ms: Long, val dir: Int)

    class Result(val events: List<Event>, val records: List<SwipeLogic.StrokeRecord>) {
        /** How many strokes each rule turned away, and how many counted ("swipe"). */
        val byResult: Map<String, Int> get() = records.groupingBy { it.result }.eachCount()
    }

    /** Feed [rows] (each as [Gestures.LOOK_COLUMNS]; t_ms may wrap once) to a fresh detector with [tuning]. */
    fun run(rows: List<IntArray>, tuning: SwipeLogic.Tuning = SwipeLogic.Tuning()): Result {
        val swipes = SwipeLogic.Swipes(tuning = tuning)
        val records = ArrayList<SwipeLogic.StrokeRecord>()
        swipes.record { records.add(it) }
        val events = ArrayList<Event>()
        var last = Long.MIN_VALUE; var wraps = 0L
        for (r in rows) {
            if (r.size < 10) continue
            var ms = r[0].toLong() + wraps
            if (ms < last) { wraps += 0x80000000L; ms += 0x80000000L }      // the mirror keeps 31 bits of its clock
            last = ms
            val d = swipes.update(ms, r[1], r[2], r[3], r[4], r[5] != 0, r[6], r[7], r[8], r[9] != 0)
            if (d != 0) events.add(Event(ms, d))
        }
        return Result(events, records)
    }
}
