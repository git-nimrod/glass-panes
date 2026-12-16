package com.nimrod.mirrorkiosk

/**
 * GET /events: "tell me when something changed", so Home Assistant need not ask every few seconds (capability `events`, the app after 1.3.2;
 * the Linux kiosk's events.py answers the same).
 *
 * The caller sends the number it last got (`since`, 0 the first time) and how long it will wait (`wait`, seconds, at most 25). The
 * answer comes as soon as the number differs, or when the wait is over:
 *
 *     {"ok":true,"seq":7,"changed":["presence"],"topics":{"presence":7,"audio":3,"screen":1,"page":2}}
 *
 * `topics` says at which number each subject last changed; `changed` is the ones newer than `since` (all of them when the app has
 * restarted and its numbers are behind the caller's). The caller then reads what it follows (/presence, /audio, /cast, /status) as
 * before. Nothing is watched while nobody waits: a waiting call compares a few values already in memory four times a second. At
 * most [MAX_WAITERS] calls wait at once (the control server has 8 request slots); one more is answered straight away.
 * Pure Kotlin: tested without a device.
 */
class Events(
    private val marks: () -> Map<String, Any?>,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    companion object {
        /** "sign" is the Linux kiosk's (its page draws the mic sign); this app draws its own, so it never lists it. */
        val TOPICS = listOf("presence", "audio", "screen", "page", "sign")
        const val MAX_WAIT_S = 25.0
        const val LOOK_EVERY_MS = 250L
        const val MAX_WAITERS = 3

        /** ?wait= as milliseconds between 0 and MAX_WAIT_S (anything else: no waiting). */
        fun waitMs(text: String?): Long {
            val v = text?.toDoubleOrNull() ?: return 0L
            if (v.isNaN()) return 0L
            return (minOf(MAX_WAIT_S, maxOf(0.0, v)) * 1000).toLong()
        }

        /** ?since= as a number of 0 or more, or null when it is not one. */
        fun since(text: String?): Long? = (text ?: "0").toLongOrNull()?.takeIf { it >= 0 }
    }

    private val last = HashMap<String, Any?>()
    private val topics = LinkedHashMap<String, Long>()
    private var seq = 0L
    private var waiters = 0

    /** Compare the marks with the last look; a subject that changed takes the next number. Returns the newest number. */
    @Synchronized fun look(): Long {
        val now = try { marks() } catch (e: Exception) { return seq }      // a part that is restarting must not end the wait
        for (t in TOPICS) {
            if (!now.containsKey(t)) continue
            if (!topics.containsKey(t) || now[t] != last[t]) { seq++; topics[t] = seq; last[t] = now[t] }
        }
        return seq
    }

    @Synchronized fun answer(since: Long): String {
        val behind = since > seq                                             // the app restarted: everything may have changed
        val changed = TOPICS.filter { t -> topics[t]?.let { behind || it > since } == true }
        return "{\"ok\":true,\"seq\":" + seq + ",\"changed\":[" + changed.joinToString(",") { "\"" + it + "\"" } + "],\"topics\":{" +
            topics.entries.joinToString(",") { "\"" + it.key + "\":" + it.value } + "}}"
    }

    @Synchronized private fun enter(): Boolean { if (waiters >= MAX_WAITERS) return false; waiters++; return true }
    @Synchronized private fun leave() { waiters-- }

    fun waitFor(since: Long, waitMs: Long): String {
        if (look() != since || waitMs <= 0 || !enter()) return answer(since)
        try {
            val end = clock() + waitMs
            while (true) {
                if (look() != since || clock() >= end) return answer(since)
                sleep(LOOK_EVERY_MS)
            }
        } finally { leave() }
    }
}
