package com.nimrod.mirrorkiosk

/**
 * How many requests the kiosk API (port 8099) answers, per path, in one-minute buckets: so Home Assistant's polling can be measured
 * on the mirror itself (/status `requests`). Paths only, never a query (the key could be in an old-style ?key=). Pure apart from
 * the clock passed in.
 */
object RequestCount {
    private const val KEEP = 6                                       // minutes kept: the one running and five full ones
    private val buckets = HashMap<Long, HashMap<String, Int>>()

    /** A path as it may be shown: letters, digits, / and _ only, at most 30 characters; anything else is "other". */
    fun clean(path: String): String = if (path.length in 1..30 && path.all { it.isLetterOrDigit() || it == '/' || it == '_' }) path else "other"

    @Synchronized fun note(path: String, nowMono: Long) {
        val m = nowMono / 60_000
        val b = buckets.getOrPut(m) { HashMap() }
        val p = clean(path)
        b[p] = (b[p] ?: 0) + 1
        buckets.keys.filter { it <= m - KEEP }.forEach { buckets.remove(it) }
    }

    /** `{"last_min":N,"last_5_min":N,"by_path_5_min":{path:N,...}}` over full minutes only (the running one is left out). */
    @Synchronized fun json(nowMono: Long): String {
        val m = nowMono / 60_000
        val last = buckets[m - 1]?.values?.sum() ?: 0
        val five = HashMap<String, Int>()
        for (k in (m - 5) until m) buckets[k]?.forEach { (p, n) -> five[p] = (five[p] ?: 0) + n }
        val top = five.entries.sortedByDescending { it.value }.take(10)
        return "{\"last_min\":" + last + ",\"last_5_min\":" + five.values.sum() + ",\"by_path_5_min\":{" +
            top.joinToString(",") { "\"" + it.key + "\":" + it.value } + "}}"
    }

    @Synchronized fun clear() = buckets.clear()
}
