package com.nimrod.mirrorkiosk.pane

/**
 * The pane the mirror is switching to by itself (a swipe), while it is being fetched. Home Assistant hears of a swipe within a tenth
 * of a second and the display's select then names the same pane, often before the fetch is done: without this the pane was fetched and
 * drawn a second time. Pure, so it is unit-tested; called from the swipe's thread and the connection's.
 */
class LocalSwitch {
    private var coming: String? = null
    private var heard = false

    /** A swipe to [id] starts. It replaces one still on its way. */
    @Synchronized fun begin(id: String) { coming = id; heard = false }

    /** Back on the pane on screen: whatever was on its way is not wanted. */
    @Synchronized fun drop() { coming = null; heard = false }

    /** Is [id] still the pane to show? */
    @Synchronized fun wanted(id: String): Boolean = coming == id

    /** The select says [pane]. True: it is on its way already, leave it. */
    @Synchronized fun hears(pane: String): Boolean { if (coming != pane) return false; heard = true; return true }

    /** The load of [id] ended, well or not. True when the select was left to it meanwhile. */
    @Synchronized fun end(id: String): Boolean { if (coming != id) return false; coming = null; return heard }
}
