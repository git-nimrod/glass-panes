// Glass Panes stand-in (not from Glassworks): the names of the folders Vitro keeps in the app's cache folder, so they are named in
// one place. Clearing the app's data (or its cache) removes them.
package dev.glassworks.web

object HaPageData {
    /** Island card sizes, learned once so a dashboard lays out right on its first frame. */
    const val CARD_SIZES_CACHE = "vitro-card-sizes"
    /** Web fonts a theme names (card-mod and themes can ask for one). */
    const val FONTS_CACHE = "vitro-fonts"
    /** Home Assistant frontend files Vitro reads (its version and translations). */
    const val FRONTEND_CACHE = "vitro-frontend"
    /** Island settings (their local port). */
    const val ISLAND_PREFS = "vitro_island"
}
