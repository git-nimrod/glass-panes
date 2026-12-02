// Glass Panes file (not from Glassworks): haTimeMs, used by HacsParityCards.kt in place of java.time. It lives in its own file so a
// plain JVM unit test can call it without loading HacsParityCards.kt, whose top-level colour table needs Android's Color class.
package dev.glassworks.engine.vitro.cards

/**
 * A Home Assistant time (`2026-11-29T16:16:09.123456+00:00`, or with `Z`) as epoch milliseconds, or null. Glass Panes change: the
 * mirror runs Android 6, which has no java.time (API 26+), so OffsetDateTime.parse failed there and a playing track's bar never moved.
 */
internal fun haTimeMs(raw: String): Long? {
    val m = Regex("""^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$""").find(raw.trim()) ?: return null
    val g = m.groupValues
    val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        clear(); set(g[1].toInt(), g[2].toInt() - 1, g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt())
    }
    val ms = g[7].take(3).padEnd(3, '0').ifEmpty { "000" }.toInt()
    val off = g[8].takeIf { it.isNotEmpty() && it != "Z" }?.let { o ->
        val d = o.substring(1).replace(":", ""); val mins = d.take(2).toInt() * 60 + d.drop(2).toInt()
        (if (o[0] == '-') -1 else 1) * mins * 60_000L
    } ?: 0L
    return cal.timeInMillis + ms - off
}
