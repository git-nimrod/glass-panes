package com.nimrod.mirrorkiosk.pane

/**
 * Where each widget of a pane goes, and whether it shows: a port of PaneRenderer.layout() in custom_components/glass_panes/player/engine.js.
 *
 * Most widgets sit at a fixed y. Widgets with `auto_height` size themselves to their content, and widgets with `flow` sit below
 * whatever they follow, so a section that grows pushes the next one down. Empty sections take no space, a divider only shows between
 * two things with content, and a widget with a rule shows only while the rule holds. An off or empty widget closes its gap unless it
 * says `when_hidden: "keep"`. Keep this and the JavaScript the same: the shared cases in the app's test resources
 * (pane/pane-layout.cases.json) run against both.
 */
object PaneLayout {
    data class Placed(val top: Double, val room: Double, val state: String)    // state: on | empty | off

    private class Rec(val top: Double, val h: Double, val empty: Boolean, val pred: Rec?, val spec: Map<String, Any?>)

    /**
     * [widgets] the pane's widgets; [natural] each widget's content height (its box height unless auto_height); [env] makes the rule
     * facts for one widget; [force] the preview's show/hide overrides. Returns each widget id's top, the room it takes and its state.
     */
    fun place(
        widgets: List<Map<String, Any?>>,
        natural: (id: String) -> Double,
        env: (widget: Map<String, Any?>, hasContent: (String) -> Boolean) -> PaneRules.Env,
        force: Map<String, String> = emptyMap(),
    ): Map<String, Placed> {
        val byId = LinkedHashMap<String, Map<String, Any?>>()
        widgets.forEach { w -> w.str("id")?.let { byId[it] = w } }
        val h = HashMap<String, Double>()
        byId.forEach { (id, w) -> h[id] = if (w.bool("auto_height")) natural(id) else (w.num("h") ?: 0.0) }
        val on = HashMap<String, Boolean>()
        val recs = HashMap<String, Rec>()
        val out = LinkedHashMap<String, Placed>()

        fun isSeparator(w: Map<String, Any?>) = w.str("type") == "divider" && w["options"].obj().str("look") != "box"
        lateinit var allowed: (String) -> Boolean
        val hasContent: (String) -> Boolean = { id -> byId[id] != null && allowed(id) && !(byId[id]!!.bool("auto_height") && h[id] == 0.0) }
        allowed = { id ->
            on[id] ?: run {
                val forced = force[id]
                if (forced != null) { on[id] = forced == "show"; forced == "show" }
                else { on[id] = false; val v = PaneRules.widgetShouldShow(byId[id]!!, env(byId[id]!!, hasContent)); on[id] = v; v }
            }
        }
        fun contentless(id: String) = !allowed(id) || (byId[id]!!.bool("auto_height") && h[id] == 0.0)
        fun after(w: Map<String, Any?>): List<String> = w["flow"].obj()["after"].let { a -> (a as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(a as? String) }

        val dependents = HashMap<String, MutableList<String>>()
        byId.forEach { (id, w) -> if (w["flow"] != null) after(w).forEach { dependents.getOrPut(it) { mutableListOf() }.add(id) } }
        fun hasContentAfter(id: String, seen: MutableSet<String>): Boolean {
            if (!seen.add(id)) return false
            return (dependents[id] ?: emptyList()).any { d -> (!isSeparator(byId[d]!!) && !contentless(d)) || hasContentAfter(d, seen) }
        }

        fun place(id: String, trail: Set<String>): Rec {
            recs[id]?.let { return it }
            val s = byId[id]!!
            var top = s.num("y") ?: 0.0
            var pred: Rec? = null
            var firstTop: Double? = null
            var hidden = !allowed(id)
            if (s["flow"] != null) {
                val f = s["flow"].obj()
                after(s).forEach { a ->
                    if (byId[a] == null || a in trail) return@forEach                  // missing or circular: ignore
                    val r = place(a, trail + id)
                    if (firstTop == null) firstTop = r.top
                    val p = if (r.empty) r.pred else r                                  // skip over empty things
                    if (p != null && (pred == null || p.top + p.h > pred!!.top + pred!!.h)) pred = p
                }
                if (pred != null) top = pred!!.top + pred!!.h + (f.num("gap") ?: 0.0)
                else if (firstTop != null) top = firstTop!!
                if (isSeparator(s) && (pred == null || pred!!.spec.str("type") == "divider" || !hasContentAfter(id, HashSet()))) hidden = true
            }
            val nothing = hidden || (s.bool("auto_height") && h[id] == 0.0)
            val keep = s.str("when_hidden") == "keep"
            val box = s.num("h") ?: 0.0
            val room = if (keep) (if (nothing) box else maxOf(h[id]!!, box)) else (if (nothing) 0.0 else h[id]!!)
            val rec = Rec(top, room, nothing && !keep, pred, s)
            recs[id] = rec
            out[id] = Placed(top, room, if (hidden) "off" else if (nothing) "empty" else "on")
            return rec
        }
        byId.keys.forEach { place(it, emptySet()) }
        return out
    }
}
