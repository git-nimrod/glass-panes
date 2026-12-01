package com.nimrod.mirrorkiosk.pane

/**
 * When the native renderer loads the display's pane again. The pane select carries `pane_revision`, which Home Assistant changes when
 * the pane on screen (or its bindings) is saved; the web player follows the same rule (player.js followEntity).
 */
object PaneRevision {
    /** Load [want] now: another pane was chosen, or the same pane was saved since it was drawn ([shown] is null until the select's
     *  revision for the pane on screen has been heard once, so a pane that was just loaded is not loaded twice). */
    fun reload(want: String, onScreen: String?, rev: String?, shown: String?): Boolean =
        want != onScreen || (rev != null && shown != null && rev != shown)
}
