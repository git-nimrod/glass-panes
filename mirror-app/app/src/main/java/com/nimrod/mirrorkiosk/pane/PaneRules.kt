package com.nimrod.mirrorkiosk.pane

/**
 * The "show when" rules and conditional formatting of the native pane: a line-by-line port of the player's
 * custom_components/glass_panes/player/conditions.js, so a pane behaves the same in a browser and drawn natively. When one changes,
 * change the other: the shared cases in the app's test resources (pane/pane-layout.cases.json) run against both.
 *
 * States are plain maps as Home Assistant sends them: {"state": "on", "attributes": {...}}. `null` = the entity does not exist,
 * NOT_LOADED = not fetched yet (or nothing bound): that is "no" for every test, so nothing flashes on while things load.
 */
object PaneRules {
    val NOT_LOADED = Any()

    class Env(
        val entityState: (slot: String) -> Any?,          // a state map, null (no such entity) or NOT_LOADED
        val hasContent: (widgetId: String) -> Boolean,
        val clockMinutes: () -> Int?,                       // minutes since midnight in the display's zone
        val clockDay: () -> String?,                        // mon .. sun
        val presence: () -> Boolean? = { null },
    )

    private val NUMBER = Regex("^[-+]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][-+]?\\d+)?$")

    fun toMinutes(hhmm: Any?): Int? {
        val m = Regex("^([01]\\d|2[0-3]):([0-5]\\d)$").find(hhmm as? String ?: return null) ?: return null
        return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
    }

    /** The start counts, the end does not; a later start runs through midnight; equal times count as the whole day. */
    fun inTimeWindow(from: Any?, to: Any?, minutes: Int): Boolean {
        val a = toMinutes(from); val b = toMinutes(to)
        if (a == null || b == null || a == b) return a != null && a == b
        return if (a < b) minutes >= a && minutes < b else minutes >= a || minutes < b
    }

    private fun isBad(s: String) = s == "unavailable" || s == "unknown"

    fun matchesState(cond: Map<String, Any?>, st: Any?): Boolean {
        if (st === NOT_LOADED) return false
        val test = cond.str("test")
        if (test == "unavailable") return st == null || isBad(jsString(st.obj()["state"]))
        if (st == null) return false
        val value = jsString(st.obj()["state"])
        if (test == "above" || test == "below") {
            val t = value.trim()
            val n = if (NUMBER.matches(t)) t.toDouble() else Double.NaN
            val limit = numberOf(cond["value"])
            if (!n.isFinite() || !limit.isFinite()) return false
            return if (test == "above") n > limit else n < limit
        }
        val wanted = (cond["value"] as? List<*> ?: listOf(cond["value"])).map { jsString(it).lowercase() }
        val isOne = value.lowercase() in wanted
        return if (test == "is") isOne else !isOne
    }

    /** JavaScript's Number(v): a number, a numeric text, or NaN. */
    private fun numberOf(v: Any?): Double = when (v) {
        is Double -> v
        is String -> v.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() ?: Double.NaN }
        is Boolean -> if (v) 1.0 else 0.0
        null -> 0.0
        else -> Double.NaN
    }

    fun evaluateCondition(c: Map<String, Any?>, env: Env): Boolean = when (c.str("kind")) {
        "has_content" -> env.hasContent(c.str("widget") ?: "")
        "empty" -> !env.hasContent(c.str("widget") ?: "")
        "entity" -> matchesState(c, env.entityState(c.str("slot") ?: ""))
        "time" -> env.clockMinutes()?.let { inTimeWindow(c["from"], c["to"], it) } ?: false
        "days" -> env.clockDay()?.let { it in c["days"].list() } ?: false
        "presence" -> { val here = env.presence() == true; if (c.str("test") == "is_not") !here else here }
        else -> false                     // a kind this version does not know never switches a widget on
    }

    fun evaluateRule(rule: Map<String, Any?>?, env: Env): Boolean {
        val list = rule?.get("conditions").list().map { it.obj() }
        if (list.isEmpty()) return true
        return if (rule?.str("match") == "any") list.any { evaluateCondition(it, env) } else list.all { evaluateCondition(it, env) }
    }

    private fun legacy(w: Map<String, Any?>): Map<String, Any?>? =
        w["flow"].obj().str("show_if")?.let { mapOf("kind" to "has_content", "widget" to it) }

    fun conditionsOf(w: Map<String, Any?>): List<Map<String, Any?>> =
        listOfNotNull(legacy(w)) + w["show_when"].obj()["conditions"].list().map { it.obj() }

    fun widgetShouldShow(w: Map<String, Any?>, env: Env): Boolean {
        legacy(w)?.let { if (!evaluateCondition(it, env)) return false }
        return evaluateRule(w["show_when"] as? Map<String, Any?>, env)
    }

    fun usesPresence(w: Map<String, Any?>) = conditionsOf(w).any { it.str("kind") == "presence" }
    fun usesClock(w: Map<String, Any?>) = conditionsOf(w).any { it.str("kind") == "time" || it.str("kind") == "days" }
    fun entitySlots(w: Map<String, Any?>) = conditionsOf(w).filter { it.str("kind") == "entity" }.mapNotNull { it.str("slot") }.distinct()

    // ---------------------------------------------------------------- conditional formatting (style_rules)

    fun styleValueOf(st: Any?, attribute: String?): Any? {
        if (st == null || st === NOT_LOADED) return null
        val m = st.obj()
        if (attribute == null) return m["state"]
        val v = m["attributes"].obj()[attribute]
        return if (v == null || v is Map<*, *> || v is List<*>) null else v
    }

    fun styleRuleMatches(rule: Map<String, Any?>, st: Any?): Boolean {
        val v = styleValueOf(st, rule.str("attribute")) ?: return false
        if (rule.str("test") == "between") {
            val t = jsString(v).trim()
            val n = if (NUMBER.matches(t)) t.toDouble() else Double.NaN
            val a = numberOf(rule["value"]); val b = numberOf(rule["to"])
            if (!n.isFinite() || !a.isFinite() || !b.isFinite()) return false
            return n >= minOf(a, b) && n <= maxOf(a, b)
        }
        return matchesState(rule, mapOf("state" to jsString(v)))
    }

    /** The style a widget wears now: its own, with the first matching rule's changes on top. */
    fun styledFor(w: Map<String, Any?>, st: Any?): Map<String, Any?> {
        val rule = w["style_rules"].list().map { it.obj() }.firstOrNull { styleRuleMatches(it, st) }
        return w["style"].obj() + rule?.get("style").obj()
    }

    // ---------------------------------------------------------------- warnings (status_summary): conditions.js checkProblem / checkInWindow

    /** A check: a plain entity id, or {entity, name, text, bad, ok, below, above, from, to}. */
    fun asChecks(list: Any?): List<Map<String, Any?>> = (list as? List<*> ?: listOfNotNull(list)).mapNotNull { k ->
        when (k) { is String -> mapOf("entity" to k); is Map<*, *> -> k.obj().takeIf { it.str("entity") != null }; else -> null }
    }

    /** Why a check warns ("low", "high", "offline", or the state itself), or null when it is fine. [st] null = no such entity. */
    fun checkProblem(k: Map<String, Any?>, st: Map<String, Any?>?): String? {
        val v = if (st == null) "unavailable" else jsString(st["state"])
        val offline = st == null || v == "unavailable" || v == "unknown"
        val t = v.trim()
        val n = if (NUMBER.matches(t) && !Regex("^[-+]?0\\d").containsMatchIn(t)) t.toDouble() else Double.NaN
        k["below"]?.let { b -> val lim = numberOf(b); return if (!n.isNaN() && n < lim) "low" else null }
        k["above"]?.let { a -> val lim = numberOf(a); return if (!n.isNaN() && n > lim) "high" else null }
        val ok = k["ok"] as? List<*>
        if (ok != null) return if (ok.none { it == v }) (if (offline) "offline" else v) else null
        val bad = k["bad"] as? List<*>
        val warns = if (bad != null) bad.any { it == v } else (offline || v.isEmpty())
        return if (warns) (if (offline) "offline" else v) else null
    }

    /** Whether the check is in its time window at [minutes] past midnight (always, for a check with no window). */
    fun checkInWindow(k: Map<String, Any?>, minutes: Int): Boolean {
        val a = toMinutes(k["from"]); val b = toMinutes(k["to"])
        if (a == null || b == null || k["from"] == k["to"]) return true
        return inTimeWindow(k["from"], k["to"], minutes)
    }
}
