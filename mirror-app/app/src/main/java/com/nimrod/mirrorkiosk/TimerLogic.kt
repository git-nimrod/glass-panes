package com.nimrod.mirrorkiosk

/**
 * Home Assistant's voice timers ("set a timer for 5 minutes", issue #13), the part with no Android in it so it can be unit tested.
 *
 * Home Assistant keeps the timers itself and only tells the mirror what happened, in VoiceAssistantTimerEventResponse (message 115,
 * aioesphomeapi api.proto): started, updated (paused, resumed, time added or taken off), cancelled, finished, each with the timer's id,
 * name, total and remaining seconds and whether it is running. It sends them only to a device that offers the TIMERS feature flag (8).
 * The mirror keeps a copy (for /esphome and the ring), and rings when one finishes, until someone stops it or RING_MAX_MS passes.
 */
object TimerLogic {
    const val STARTED = 0
    const val UPDATED = 1
    const val CANCELLED = 2
    const val FINISHED = 3

    /** Longest the mirror rings for a finished timer when nobody stops it. */
    const val RING_MAX_MS = 120_000L

    /** One timer as Home Assistant last described it. `seenAt` is the app's monotonic clock (ms) when `secondsLeft` was true. */
    data class Timer(val id: String, val name: String, val totalSeconds: Int, val secondsLeft: Int, val active: Boolean, val seenAt: Long) {
        /** Seconds left now (a paused timer does not count down). */
        fun leftAt(now: Long): Int = if (!active) secondsLeft else maxOf(0, secondsLeft - ((now - seenAt) / 1000).toInt())
    }

    /** What the mirror should do about an event. */
    enum class Ring { NONE, START, STOP }

    /** The running copy of the timers, plus which finished one is ringing. Not thread-safe by itself: the caller locks. */
    class Board {
        private val timers = LinkedHashMap<String, Timer>()
        var ringing: String? = null; private set
        private var ringSince = 0L

        fun all(): List<Timer> = timers.values.toList()

        /** Apply one event from Home Assistant. Returns whether to start or stop the ring. */
        fun apply(event: Int, t: Timer, now: Long): Ring = when (event) {
            STARTED, UPDATED -> { timers[t.id] = t; Ring.NONE }
            CANCELLED -> {
                timers.remove(t.id)
                if (ringing == t.id) { ringing = null; Ring.STOP } else Ring.NONE
            }
            FINISHED -> {
                timers.remove(t.id)
                ringing = t.id; ringSince = now
                Ring.START
            }
            else -> Ring.NONE
        }

        /** Someone stopped the ring (the wake word, a voice turn, or GET /voice/timer/stop). True if it was ringing. */
        fun dismiss(): Boolean { val was = ringing != null; ringing = null; return was }

        /** Should the ring go on? False once nobody has stopped it for RING_MAX_MS (it is then dismissed). */
        fun keepRinging(now: Long): Boolean {
            if (ringing == null) return false
            if (now - ringSince >= RING_MAX_MS) { ringing = null; return false }
            return true
        }

        /** For /esphome: names and seconds only. */
        fun json(now: Long): String = "{\"ringing\":" + (ringing != null) + ",\"timers\":[" + timers.values.joinToString(",") {
            "{\"name\":\"" + AudioLogic.jsonEscape(it.name) + "\",\"total_s\":" + it.totalSeconds + ",\"left_s\":" + it.leftAt(now) +
                ",\"running\":" + it.active + "}"
        } + "]}"
    }

    /** Read VoiceAssistantTimerEventResponse: event_type 1, timer_id 2, name 3, total_seconds 4, seconds_left 5, is_active 6. */
    fun parse(payload: ByteArray, now: Long): Pair<Int, Timer> {
        val f = EspProto.parse(payload)
        return f.int(1) to Timer(f.string(2), f.string(3), f.int(4), f.int(5), f.bool(6), now)
    }
}

/** Continued conversation (issue #14): what Home Assistant's intent-end event says about the next turn. */
object FollowUp {
    /**
     * Home Assistant (esphome/assist_satellite.py) sends, on INTENT_END: conversation_id, continue_conversation ("1" or "0", from
     * str(int(...))) and speech. Returns the conversation to carry on, or null when no answer is expected.
     */
    fun fromIntentEnd(data: Map<String, String>): String? =
        if (data["continue_conversation"] == "1") data["conversation_id"] ?: "" else null
}
