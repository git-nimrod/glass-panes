package com.nimrod.mirrorkiosk.pane

/**
 * Home Assistant's subscribe_entities messages for the native pane: "a" whole states, "c" changes ("+" what is set, "-" attributes that
 * went away), "r" removed entities. Short keys: s state, a attributes, c context, lc last changed, lu last updated (seconds).
 * The same rules as the player's data.js _applyEntities (and home-assistant-js-websocket's entities.ts). Pure, so it is tested.
 */
class EntityStream {
    private val states = HashMap<String, Map<String, Any?>>()

    fun state(id: String): Map<String, Any?>? = states[id]
    fun has(id: String) = states.containsKey(id)

    /** Apply one event; returns the ids that changed (a removed one included). */
    fun apply(ev: Map<String, Any?>): List<String> {
        val changed = ArrayList<String>()
        for ((id, raw) in ev["a"].obj()) {
            val c = raw.obj()
            val lc = c.num("lc")
            val next = mapOf("entity_id" to id, "state" to c["s"], "attributes" to c["a"].obj(),
                "last_changed" to lc, "last_updated" to (c.num("lu") ?: lc))
            // the same state sent again (a new subscription, a reconnect) redraws nothing (Glassworks, Dec 2026)
            if (states[id] != next) changed.add(id)
            states[id] = next
        }
        for ((id, raw) in ev["c"].obj()) {
            val old = states[id] ?: continue
            val add = raw.obj()["+"].obj(); val gone = raw.obj()["-"].obj()
            val next = HashMap(old)
            val attrs = LinkedHashMap(old["attributes"].obj())
            if (add.containsKey("s")) next["state"] = add["s"]
            add.num("lc")?.let { next["last_changed"] = it; next["last_updated"] = it } ?: add.num("lu")?.let { next["last_updated"] = it }
            add["a"].obj().forEach { (k, v) -> attrs[k] = v }
            gone["a"].list().forEach { attrs.remove(it as? String) }
            next["attributes"] = attrs
            states[id] = next
            changed.add(id)
        }
        ev["r"].list().forEach { (it as? String)?.let { id -> states.remove(id); changed.add(id) } }
        return changed
    }

    fun clear() = states.clear()
}
