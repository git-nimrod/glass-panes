// Glass Panes stand-in (not from Glassworks): the one engine type Vitro still names. In Glassworks a Page is a web page an engine
// draws (GeckoView, or Vitro itself); Vitro asks for one only to put a card it can't draw in a browser box ("web island"), through
// `VitroCardContext.openIslandPage`. The Mirror Kiosk app gives it none and draws such cards in its own boxes (PaneIsland.kt).
package dev.glassworks.engine

import android.view.View

/** A web page shown in [view]. Main thread. */
interface Page {
    val view: View

    fun load(url: String)

    /** Shown (true) or hidden (false) while it stays in place: a hidden page may slow its timers. */
    fun setActive(active: Boolean) {}

    /** Ends the page for good; every later call does nothing. */
    fun close() {}
}

/** A card the dashboard draws in a browser box instead: where it is on the view, and why. */
data class CardInBrowser(val where: String, val why: String)
