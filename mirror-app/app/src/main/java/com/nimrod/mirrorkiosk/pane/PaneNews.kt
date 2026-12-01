package com.nimrod.mirrorkiosk.pane

/**
 * The news rules of the player, pure so they are tested against the player's own answers (pane/news.cases.json): which headlines read
 * in a glance (widgets.js quick, cleanTitle), which group of stories shows now (newsPage), the rss widget's pick (rss.js feedStories,
 * storyAge) and the countdown's days (timebits.js daysBetween, nextTarget, countdownWords).
 */
object PaneNews {
    private val I = RegexOption.IGNORE_CASE
    private val MEDIA_TAG = Regex("^\\s*(watch live|watch|listen|video|photos?|podcast|livestream|live stream|gallery)\\s*[:|\\u2013\\u2014-]", I)
    private val MEDIA_WORD = Regex("\\b(full episode|podcast|livestream|live stream|watch live|in photos)\\b", I)
    private val TEASER_OPEN = Regex("^(how|why|what|who|when|where|here's|here\\u2019s|here is|opinion|podcast|photos|video|quiz|do you|does|did you|is it|are you|can you|should you|inside|behind|meet|a look|explaining|understanding)\\b", I)
    private val LABEL_OPEN = Regex("^the (hidden|real|secret|untold|surprising|true|truth|cost|price|toll|state|future|rise|fall|problem|trouble|case|story|reason|debate|crisis|quiet|silent|growing)( \\w+)? (of|for|with|behind|about|against|facing)\\b", I)
    private val TEASER_TAIL = Regex("(here['\\u2019]s (why|what|how|the catch|the deal)|why (it|that|this) matters|what (it|this|that) means( for [^.:]*)?|what happens next|what comes next|what('s| is) next|what (we|to|you) (know|expect)|what you (need|should) (to )?know|(experts|analysts) weigh in|find out|you won['\\u2019]t believe|may surprise you)\\s*[.!:\\u2026]*$", I)
    private val TEASER_PHRASE = Regex("\\b(signs of|what to know|things to know|tips for|explained|recipe|you need to know|everything to know)\\b", I)
    private val CLEAN = Regex("^(WATCH LIVE|WATCH|LISTEN|LIVE UPDATES|LIVE|ANALYSIS|BREAKING)\\s*:\\s*", I)

    fun cleanTitle(t: String): String = t.replace(CLEAN, "").trim()

    /** A headline that reads in a glance and says something, no longer than [max]. */
    fun quick(t: String, max: Int): Boolean {
        if (MEDIA_TAG.containsMatchIn(t) || MEDIA_WORD.containsMatchIn(t)) return false
        val c = cleanTitle(t)
        if (TEASER_OPEN.containsMatchIn(c) || TEASER_PHRASE.containsMatchIn(c) || TEASER_TAIL.containsMatchIn(c) || Regex("\\?|\\u2026|\\.\\.\\.").containsMatchIn(c)) return false
        if (LABEL_OPEN.containsMatchIn(c) && !Regex("\\d").containsMatchIn(c)) return false
        return c.length <= max
    }

    /** Where the shown group starts: [per] stories at a time, the next group every [minutes] (0: always the first). */
    fun newsPage(count: Int, per: Int, minutes: Double, now: Long): Int =
        if (minutes == 0.0) 0 else ((Math.floor(now / (minutes * 60000)).toLong() % maxOf(1, Math.ceil(count / per.toDouble()).toInt())) * per).toInt()

    /** "3h", "2d": how long ago a story came out ([seconds], Unix), or "" when the feed gave no date. */
    fun storyAge(seconds: Double?, nowMs: Long): String {
        if (seconds == null || seconds == 0.0) return ""
        val min = maxOf(0L, PaneFormat.jsRound((nowMs - seconds * 1000) / 60000))
        return if (min < 60) "${maxOf(min, 1)}m" else if (min < 48 * 60) "${PaneFormat.jsRound(min / 60.0)}h" else "${PaneFormat.jsRound(min / 1440.0)}d"
    }

    /** rss.js feedStories: teasers left out (unless skip_teasers is false), long ones left out or shortened, at most max_stories. */
    fun feedStories(items: List<Map<String, Any?>>, o: Map<String, Any?>): List<Map<String, Any?>> {
        val max = (o.num("max_headline_chars") ?: 140.0).toInt().let { if (it == 0) 140 else it }
        val skip = o["skip_teasers"] != false
        val limit = minOf(maxOf((o.num("max_stories") ?: 3.0).toInt().let { if (it == 0) 3 else it }, 1), 10)
        val out = ArrayList<Map<String, Any?>>()
        for (item in items) {
            val raw = item.str("title") ?: continue
            if (raw.isEmpty()) continue
            var title = cleanTitle(raw)
            if (skip && !quick(raw, max)) continue
            if (!skip && title.length > max) title = title.substring(0, max - 1).replace(Regex("\\s+\\S*$"), "") + "…"
            out.add(item + ("title" to title))
            if (out.size >= limit) break
        }
        return out
    }

    /** timebits.js daysBetween: whole days from [today] to [target] (year, month, day). */
    fun daysBetween(today: Triple<Int, Int, Int>, target: Triple<Int, Int, Int>): Int {
        fun utc(t: Triple<Int, Int, Int>) = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { clear(); set(t.first, t.second - 1, t.third) }.timeInMillis
        return PaneFormat.jsRound((utc(target) - utc(today)) / 86_400_000.0).toInt()
    }

    /** timebits.js nextTarget: "YYYY-MM-DD" once, or "MM-DD" every year (this year's, or next year's once it has passed). */
    fun nextTarget(target: String?, today: Triple<Int, Int, Int>): Triple<Int, Int, Int>? {
        val m = Regex("^(?:(\\d{4})-)?(\\d{2})-(\\d{2})$").matchEntire(target ?: "") ?: return null
        val mo = m.groupValues[2].toInt(); val d = m.groupValues[3].toInt()
        if (m.groupValues[1].isNotEmpty()) return Triple(m.groupValues[1].toInt(), mo, d)
        val thisYear = Triple(today.first, mo, d)
        return if (daysBetween(today, thisYear) >= 0) thisYear else Triple(today.first + 1, mo, d)
    }

    /** timebits.js countdownWords: the big part and the small part. */
    fun countdownWords(days: Int, label: String): Pair<String, String> =
        if (days == 0) "Today" to label else days.toString() to ((if (days == 1) "day" else "days") + if (label.isNotEmpty()) " until $label" else "")
}
