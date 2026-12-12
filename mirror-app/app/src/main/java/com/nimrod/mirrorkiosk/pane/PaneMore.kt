package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import java.io.File

/**
 * Phase 3a of the native pane: news (Home Assistant feed entities, a week's pile kept on the mirror), rss (the integration's feed
 * cache), countdown and table. Rules come from PaneNews and PaneFormat (tested against the player); the views follow widgets.js,
 * rss.js, timebits.js and the player's CSS (.gp-story, .gp-headline, .gp-label, .gp-cd-*).
 */
object PaneMore {
    private const val LP_WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private const val LP_FILL = ViewGroup.LayoutParams.MATCH_PARENT

    /** A 1 px line under a story (.gp-story's border-bottom, the theme's rule colour). */
    internal class Rule(ctx: Context, private val color: Int) : View(ctx) {
        private val p = Paint().apply { this.color = this@Rule.color }
        override fun onDraw(c: Canvas) { c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p) }
    }

    /** The player's .gp-story: .3em above and below and a 1 px rule under it, except the last one (.gp-story:last-child: no rule, nothing
     *  below, so it never doubles up with a divider placed under the widget); then its lines. */
    internal fun story(ctx: Context, host: PaneView, S: Float, lines: List<View>, last: Boolean, rule: Boolean = true): LinearLayout {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, Math.round(S * 0.3f), 0, if (last) 0 else Math.round(S * 0.3f)) }
        lines.forEach { box.addView(it, LinearLayout.LayoutParams(LP_FILL, LP_WRAP)) }
        val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(box, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
        if (!last && rule) wrap.addView(Rule(ctx, PaneLook.extra(host.theme).getValue("rule")), LinearLayout.LayoutParams(LP_FILL, 1))
        return wrap
    }

    // ------------------------------------------------------------------------------------------------ news (feed entities)

    /** A headline's line height: the style's own when set (player.css .gp-headline, var(--gp-line-height, 1.12)). */
    fun headLh(style: Map<String, Any?>): Float = (style["line_height"] as? Number)?.toFloat()?.takeIf { it > 0f } ?: 1.12f

    open class News(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        protected val ctx = ctx

        // what a build may change (the personal build's justified headlines, short break lines and feed clean-up)
        /** Keep a saved story? [names]: the names of the feeds the widget has now. */
        protected open fun keep(src: String, names: List<String>): Boolean = true
        /** One headline (i: its place in the group). */
        protected open fun headline(i: Int, size: Float, text: String): View = PaneWidgets.text(ctx, host, style, size, fg, headLh(style), align).apply { this.text = text }
        /** One story's box with its lines. */
        protected open fun storyBox(i: Int, count: Int, lines: List<View>): View = story(ctx, host, S, lines, last = i == count - 1)
        /** The words when there is no story (null: nothing at all). */
        protected open val emptyText: String? get() = "Slow news day."
        private data class Story(val title: String, val link: String, val src: String, val text: String, val t: Long, val all: Boolean)
        private val pile = ArrayList<Story>()
        private var cands: List<Story> = emptyList()
        private var loaded = false
        private var lastStates: String? = null
        private var shownKey: String? = null
        private val file: File get() = File(ctx.filesDir, "pane-news/" + (host.paneId + "_" + id).replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json")

        init { load() }

        override fun isEmpty() = box.childCount == 0

        /** The pile of stories this widget has seen (a week, at most 40), kept on the mirror like the player keeps it in the browser. */
        private fun load() = try {
            Json.parse(file.readText()).list().map { it.obj() }.forEach { n ->
                pile.add(Story(n.str("title") ?: "", n.str("link") ?: "", n.str("src") ?: "", n.str("text") ?: "", n.num("t")?.toLong() ?: 0L, n["all"] == true))
            }
        } catch (e: Exception) { }

        private fun save() = try {
            file.parentFile?.mkdirs()
            file.writeText(Json.write(pile.map { mapOf("title" to it.title, "link" to it.link, "src" to it.src, "text" to it.text, "t" to it.t.toDouble(), "all" to it.all) }))
        } catch (e: Exception) { }

        override fun render(now: Long, zone: String?) {
            val o = opts
            val feeds = PaneRules.asChecks(host.slotValue(id, "feeds"))
            if (feeds.any { !host.io.hasState(it.str("entity")!!) }) return
            val states = feeds.map { host.io.state(it.str("entity")!!) }
            val sig = states.toString()
            if (sig != lastStates) {
                lastStates = sig
                states.forEachIndexed { i, s ->
                    val st = s?.get("state")?.let { jsString(it) }
                    if (st == null || st in setOf("unknown", "unavailable", "")) return@forEachIndexed
                    val a = s["attributes"].obj()
                    val title = a.str("title"); val link = a.str("link")
                    if (title.isNullOrEmpty() || link.isNullOrEmpty()) return@forEachIndexed
                    @Suppress("DEPRECATION")
                    val plain = PaneText.collapse(android.text.Html.fromHtml(a.str("description") ?: "").toString()).take(320)
                    val story = Story(title.trim(), link, feeds[i].str("name") ?: a.str("friendly_name") ?: "", plain,
                        PaneFormat.parseIso(st) ?: now, feeds[i].str("filter") != "keywords")
                    if (pile.none { it.link == story.link || it.title == story.title }) pile.add(story)
                }
                val cut = now - 7 * 86_400_000L
                val names = feeds.mapNotNull { it.str("name")?.takeIf { n -> n.isNotEmpty() } }
                val kept = pile.filter { it.t > cut && keep(it.src, names) }.sortedByDescending { it.t }.take(40)
                pile.clear(); pile.addAll(kept); save()
                val kws = o["keywords"].list().mapNotNull { (it as? String)?.lowercase() }.map { Regex("[^a-z]" + Regex.escape(it) + "[^a-z]") }
                fun counts(n: Story) = n.all || kws.isEmpty() || kws.any { it.containsMatchIn((" " + n.title + " " + n.text + " ").lowercase()) }
                val max = (o.num("max_headline_chars") ?: 110.0).toInt().let { if (it == 0) 110 else it }
                val big = pile.filter { counts(it) && PaneNews.quick(it.title, max) }
                val ageMs = ((o.num("max_age_hours") ?: 36.0).let { if (it == 0.0) 36.0 else it } * 3_600_000).toLong()
                val fresh = big.filter { now - it.t < ageMs }
                cands = (fresh + big.filter { it !in fresh }).take(12)
                loaded = true
            }
            if (!loaded) return
            val per = (o.num("max_stories") ?: 1.0).toInt().let { if (it == 0) 1 else it }
            val at = PaneNews.newsPage(cands.size, per, o.num("rotate_minutes") ?: 0.0, now)
            val pick = cands.drop(at).take(per)
            val key = pick.joinToString("|") { it.title } + style.hashCode()
            if (key == shownKey) return
            shownKey = key
            box.removeAllViews()
            pick.forEachIndexed { i, n ->
                val size = if (i > 0 && !o.bool("same_size")) Math.round(S * 0.8f).toFloat() else S
                val lines = arrayListOf(headline(i, size, PaneNews.cleanTitle(n.title)))
                if (o.bool("show_source") && n.src.isNotEmpty())
                    lines.add(PaneWidgets.text(ctx, host, style, S, color("dim"), lh, align, spacingEm = 0.1f, upper = true).apply { text = n.src })
                box.addView(storyBox(i, pick.size, lines), LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
            }
            val none = emptyText
            if (pick.isEmpty() && none != null) box.addView(PaneWidgets.text(ctx, host, style, S, color("dim"), lh, align).apply { text = none },
                LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
        }
    }

    // ------------------------------------------------------------------------------------------------ rss (the integration's feed cache)

    class Rss(spec: Map<String, Any?>, ctx: Context, host: PaneView) :
        PaneData.Fetching<Map<String, Any?>>(spec, WholeRows(ctx, spec.bool("auto_height")), host) {
        private val box = view as LinearLayout
        private val ctx = ctx
        private var drawn: String? = null
        override val every: Long get() = (minOf(maxOf(PaneFormat.jsRound((opts.num("refresh_minutes") ?: 30.0).let { if (it == 0.0) 30.0 else it } / 2), 5L), 60L)) * 60_000L

        override fun isEmpty() = box.childCount == 0

        override fun fetch(now: Long, zone: String?): Map<String, Any?> =
            host.io.get("/api/glass_panes/feed?pane=" + java.net.URLEncoder.encode(host.paneId, "UTF-8") + "&widget=" + java.net.URLEncoder.encode(id, "UTF-8")).obj()

        override fun draw(now: Long, zone: String?) {
            val r = data ?: return
            val o = opts
            val items = r["items"].list().map { it.obj() }
            val key = (r.str("hash") ?: "") + "|" + (if (items.isEmpty()) r.str("problem") ?: "" else "") +
                (if (o.bool("show_time")) "|" + now / 3_600_000 else "") + style.hashCode()
            if (key == drawn) return
            drawn = key
            box.removeAllViews()
            val pick = PaneNews.feedStories(items, o)
            pick.forEachIndexed { i, n ->
                val hs = if (i > 0) S * 0.85f else S
                val lines = arrayListOf<View>(PaneWidgets.text(ctx, host, style, if (i > 0) Math.round(hs).toFloat() else S, fg, headLh(style), align)
                    .apply { text = n.str("title") })
                // rss.js: the summary a step under its own headline (78%), so after the first story it no longer outgrows the headline
                if (o.bool("show_summary") && !n.str("summary").isNullOrEmpty())
                    lines.add(PaneWidgets.text(ctx, host, style, Math.round(hs * 0.78f).toFloat(), color("dim"), lh, align).apply { text = PaneText.collapse(n.str("summary")!!) })
                val meta = listOf(if (o.bool("show_source")) r.str("title") ?: "" else "", if (o.bool("show_time")) PaneNews.storyAge(n.num("time"), now) else "")
                    .filter { it.isNotEmpty() }.joinToString(" · ")
                if (meta.isNotEmpty()) lines.add(PaneWidgets.text(ctx, host, style, S, color("dim"), lh, align, spacingEm = 0.1f, upper = true).apply { text = meta })
                box.addView(story(ctx, host, S, lines, last = i == pick.size - 1), LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
            }
            if (pick.isEmpty()) {
                val msg = if (o.str("url").isNullOrEmpty()) "Add a feed address in More options"
                          else if (r.str("problem") != null && items.isEmpty()) "News unavailable" else "Slow news day."
                box.addView(PaneWidgets.text(ctx, host, style, S, color("dim"), lh, align).apply { text = msg }, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
            }
        }
    }

    /** A column that shows only whole rows (rss.js): a story that would hang past the bottom of the box is hidden, unless the
     *  widget grows to fit. INVISIBLE, not GONE, so hiding it never asks for another layout pass. */
    class WholeRows(ctx: Context, private val grows: Boolean) : LinearLayout(ctx) {
        init { orientation = VERTICAL }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            for (i in 0 until childCount) getChildAt(i).let { c ->
                val v = if (grows || i == 0 || c.bottom <= height + 1) View.VISIBLE else View.INVISIBLE
                if (c.visibility != v && c.visibility != View.GONE) c.visibility = v
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ countdown

    /** timebits.js fillBox: the biggest size (binary search, 6 px up) at which [tv] fits [w] x [h]; one line when [oneLine]. */
    private fun fillBox(tv: PaneView.CssTextView, lineHeight: Float, spacingEm: Float, w: Int, h: Float, max: Float, oneLine: Boolean): Float {
        fun fits(size: Float): Boolean {
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            tv.letterSpacing = spacingEm
            tv.cssLines(lineHeight)
            if (oneLine) return Math.ceil(tv.paint.measureText(tv.text.toString()).toDouble()) <= w + 1 && lineHeight * size <= h + 1
            tv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return tv.measuredHeight <= h + 1
        }
        var lo = 6f; var hi = maxOf(8f, max)
        if (fits(hi)) return hi
        while (hi - lo > 0.5f) { val mid = (lo + hi) / 2; if (fits(mid)) lo = mid else hi = mid }
        fits(lo)
        return lo
    }

    class Countdown(spec: Map<String, Any?>, ctx: Context, host: PaneView) :
        PaneData.Fetching<Pair<Int?, String>>(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx
        private var shownKey: String? = null
        override val every: Long get() = if (host.entityOf(id, "calendar") != null) 30 * 60_000L else 60_000L

        init { box.clipChildren = true; box.clipToPadding = true }

        override fun isEmpty() = box.childCount == 0

        private fun today(now: Long, zone: String?) = PaneText.parts(now, zone).let { Triple(it.y, it.mo, it.d) }

        override fun fetch(now: Long, zone: String?): Pair<Int?, String> {
            val o = opts
            val today = today(now, zone)
            val cal = host.entityOf(id, "calendar")
            if (cal != null) {
                val from = PaneText.dayStart(now, 0, zone)
                val want = (o.str("match") ?: "").trim().lowercase()
                fun ask(days: Int) = try { host.io.calendar(cal, from, from + days * 86_400_000L) } catch (e: Exception) { null }
                fun fits(l: List<Map<String, Any?>>) = l.any { want.isEmpty() || jsString(it["summary"]).lowercase().contains(want) }
                var list = ask(32) ?: throw IllegalStateException("calendar")
                if (!fits(list)) list = ask(366) ?: emptyList()
                val best = list.filter { want.isEmpty() || jsString(it["summary"]).lowercase().contains(want) }.mapNotNull { e ->
                    val st = e["start"].obj()
                    val p = st.str("date")?.let { Triple(it.substring(0, 4).toInt(), it.substring(5, 7).toInt(), it.substring(8, 10).toInt()) }
                        ?: st.str("dateTime")?.let { PaneFormat.parseIso(it) }?.let { today(it, zone) } ?: return@mapNotNull null
                    Pair(e, p)
                }.filter { PaneNews.daysBetween(today, it.second) >= 0 }.minByOrNull { PaneNews.daysBetween(today, it.second) }
                    ?: return null to ""
                // the event's own name (a label set for a fixed date would name the wrong event); with `match`, label names the matches
                val name = jsString(best.first["summary"]).trim()
                val label = o.str("label")?.takeIf { it.isNotEmpty() }
                return PaneNews.daysBetween(today, best.second) to ((if (!o.str("match").isNullOrBlank()) label else null) ?: name.ifEmpty { label ?: "" })
            }
            val target = PaneNews.nextTarget(o.str("target"), today)
            return (target?.let { PaneNews.daysBetween(today, it) }) to (o.str("label") ?: "")
        }

        override fun draw(now: Long, zone: String?) {
            val (days, label) = data ?: return
            val o = opts
            val key = "$days|$label|${o.str("style")}|${style.hashCode()}"
            if (key == shownKey) return
            shownKey = key
            box.removeAllViews()
            val w = width; val h = (spec.num("h") ?: 0.0).toFloat()
            if (days == null || days < 0) {
                o.str("done_text")?.let { t -> line(t, w, h) }
                return
            }
            val (big, small) = PaneNews.countdownWords(days, label)
            if (o.str("style") == "line") { line(if (days == 0) (if (label.isNotEmpty()) "$label is today" else "Today") else "$big $small", w, h); return }
            val bigH = h * 0.72f; val smallH = h - bigH
            val b = PaneWidgets.text(ctx, host, style, S, fg, 1f, align, weight = 700, spacingEm = -0.03f).apply { text = big; setSingleLine(true) }
            fillBox(b, 1f, -0.03f, w, bigH, bigH * 1.1f, true)
            box.addView(b, LinearLayout.LayoutParams(LP_FILL, Math.round(bigH)))
            val s = PaneWidgets.text(ctx, host, style, S, color("dim"), 1.15f, align).apply { text = small }
            fillBox(s, 1.15f, 0f, w, smallH, smallH * 0.7f, false)
            box.addView(s, LinearLayout.LayoutParams(LP_FILL, Math.round(smallH)))
        }

        private fun line(t: String, w: Int, h: Float) {
            val tv = PaneWidgets.text(ctx, host, style, S, fg, 1.1f, align).apply { text = t }
            fillBox(tv, 1.1f, 0f, w, h, (style.num("size") ?: 48.0).toFloat(), false)
            box.addView(tv, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
        }
    }

    // ------------------------------------------------------------------------------------------------ table

    /** CSS grid with `auto` columns, the given gaps and `align-items: baseline`: each column as wide as its widest cell. */
    private class Grid(ctx: Context, private val cols: Int, private val colGap: Int, private val rowGap: Int, private val aligns: List<String>) : ViewGroup(ctx) {
        private val colW = IntArray(cols)
        override fun onMeasure(ws: Int, hs: Int) {
            colW.fill(0)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                colW[i % cols] = maxOf(colW[i % cols], c.measuredWidth)
            }
            var h = 0
            rows().forEachIndexed { r, row -> h += rowHeight(row) + if (r > 0) rowGap else 0 }
            setMeasuredDimension(MeasureSpec.getSize(ws), h)
        }
        private fun rows() = (0 until childCount).map { getChildAt(it) }.chunked(cols)
        private fun base(v: View) = (v as? android.widget.TextView)?.baseline?.takeIf { it >= 0 } ?: v.measuredHeight
        private fun rowHeight(row: List<View>): Int { val b = row.maxOf { base(it) }; return row.maxOf { b - base(it) + it.measuredHeight } }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var y = 0
            rows().forEach { row ->
                val baseline = row.maxOf { base(it) }
                var x = 0
                row.forEachIndexed { i, v ->
                    val left = x + when (aligns.getOrNull(i)) { "right" -> colW[i] - v.measuredWidth; "center" -> (colW[i] - v.measuredWidth) / 2; else -> 0 }
                    val top = y + baseline - base(v)
                    v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
                    x += colW[i] + colGap
                }
                y += rowHeight(row) + rowGap
            }
        }
    }

    class Table(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx
        private var shownKey: String? = null

        override fun render(now: Long, zone: String?) {
            val o = opts
            val ids = ((host.slotValue(id, "rows") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "rows") as? String))
                .take((o.num("max_rows") ?: 8.0).toInt().let { if (it == 0) 8 else it })
            if (ids.any { !host.io.hasState(it) }) return
            val cols = o["columns"].list().map { it.obj() }
            val cells = ids.map { eid -> val st = host.io.state(eid); cols.map { c -> host.format.tableCell(c, st, eid, zone, now).let { (t, raw) -> PaneFormat.cssText(t) to raw } } }
            val key = cells.toString() + style.hashCode()
            if (key == shownKey) return
            shownKey = key
            box.removeAllViews()
            if (cols.isEmpty()) return
            val size = (style.num("size") ?: 28.0).toFloat()
            val grid = Grid(ctx, cols.size, Math.round(size * 0.9f), Math.round(size * 0.3f), cols.map { it.str("align") ?: "left" })
            if (o["show_header"] != false && cols.any { !it.str("header").isNullOrEmpty() }) cols.forEach { c ->
                grid.addView(PaneWidgets.text(ctx, host, style, Math.round(size * 0.7f).toFloat(), color("dim"), lh, c.str("align"), upper = true)
                    .apply { text = PaneFormat.cssText(c.str("header") ?: ""); letterSpacing = 1f / textSize })
            }
            cells.forEach { row -> row.forEachIndexed { i, (text, raw) ->
                val c = cols[i]
                val rule = c["style_rules"].list().map { it.obj() }.firstOrNull { PaneRules.styleRuleMatches(it, mapOf("state" to (raw?.let { r -> jsString(r) } ?: ""))) }
                val s = rule?.get("style").obj()
                if (s["icon"] != null) { host.onUnsupported("table: a style rule that changes the icon"); return }
                val cellStyle = style + s.filterKeys { it in setOf("weight") }
                val cellSize = s.num("size")?.toFloat() ?: size
                val tv = PaneWidgets.text(ctx, host, cellStyle, cellSize, s["color"]?.let { color(it) } ?: fg, lh, c.str("align")).apply { this.text = text }
                s.num("opacity")?.let { tv.alpha = it.toFloat() }
                grid.addView(tv)
            } }
            box.addView(grid, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
        }
    }
}
