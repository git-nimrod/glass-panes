package com.nimrod.mirrorkiosk.pane

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Which entities the pane on screen has looked at, so a change to any other one does not lay the whole pane out again. The mirror
 * follows the entities of every pane it has shown since it connected (swiping back is then instant), so a lamp on a pane shown this
 * morning used to redraw the clock pane all day. A widget that looks at one entity only when another says so is covered: the change
 * of that other one redraws the pane, and then the new one is looked at too. Read from any thread.
 */
class PaneReads {
    private val ids: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun note(id: String) { if (id !in ids) ids.add(id) }
    /** Another pane comes up: it says for itself what it looks at. */
    fun clear() = ids.clear()
    /** Does a change of [changed] matter to the pane on screen? [always]: the display's own entities (its pane select carries the corner camera). */
    fun touches(changed: Collection<String>, vararg always: String?): Boolean = changed.any { it in ids || it in always }
}
