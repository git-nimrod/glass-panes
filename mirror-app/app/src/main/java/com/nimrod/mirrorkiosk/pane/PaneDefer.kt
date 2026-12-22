package com.nimrod.mirrorkiosk.pane

/**
 * Which widgets may wait to be built until their show_when rule holds, so a pane that swaps alternatives in one spot (a rain radar
 * on wet days, a commute tile on work mornings) only pays for the one that shows. A hidden widget otherwise is fully built and keeps
 * working out of sight: a live map keeps fetching tiles, a video keeps its decoder.
 *
 * A widget can wait only when nothing needs it while it is off:
 * - its rule uses only entity, time and days conditions (presence fades widgets in and out, and a fade needs the widget there);
 * - it has a fixed height (no auto_height: the layout measures those) and no flow (it moves nothing and nothing moves it);
 * - no other widget looks at it (has_content / empty conditions, flow.after, flow.show_if): they need to know its content;
 * - the pane does not fade widgets (motion.widgets "fade"), and it is not a whole-screen decoration.
 * Everything else is built at once, as before.
 */
object PaneDefer {
    private val KINDS = setOf("entity", "time", "days")

    /** The ids that other widgets look at: built at once, because their content decides another widget's place or rule. */
    fun watched(widgets: List<Map<String, Any?>>): Set<String> {
        val out = HashSet<String>()
        for (w in widgets) {
            PaneRules.conditionsOf(w).forEach { c -> if (c.str("kind") in setOf("has_content", "empty")) c.str("widget")?.let { out.add(it) } }
            w["flow"].obj()["after"].let { a -> (a as? List<*>)?.forEach { (it as? String)?.let(out::add) } ?: (a as? String)?.let(out::add) }
        }
        return out
    }

    /** [w] may be left unbuilt while its rule is off ([watched] from [watched], [fades] the pane's motion.widgets is "fade"). */
    fun deferrable(w: Map<String, Any?>, watched: Set<String>, fades: Boolean): Boolean {
        if (fades) return false
        val id = w.str("id") ?: return false
        if (id in watched || w.bool("auto_height") || w["flow"] != null) return false
        if (w["options"].obj().bool("whole_screen")) return false
        val rule = w["show_when"].obj()
        val conditions = rule["conditions"].list().map { it.obj() }
        return conditions.isNotEmpty() && conditions.all { it.str("kind") in KINDS }
    }

    /** The ids of [widgets] that may wait, for a pane whose motion.widgets is [motion]. */
    fun deferrableIds(widgets: List<Map<String, Any?>>, motion: String?): Set<String> {
        val seen = watched(widgets)
        return widgets.filter { deferrable(it, seen, motion == "fade") }.mapNotNull { it.str("id") }.toSet()
    }
}
