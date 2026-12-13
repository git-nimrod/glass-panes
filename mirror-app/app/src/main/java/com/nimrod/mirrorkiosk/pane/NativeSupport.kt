package com.nimrod.mirrorkiosk.pane

/**
 * Can the native pane draw this pane exactly like the player? Only then is it drawn natively; otherwise the mirror keeps showing it
 * in the web player as today, so a pane never looks different or loses something because a widget or option is not native yet.
 * Each widget type lists the options the native code handles; any other option set on a widget sends the whole pane to the web
 * player. The list grows as widgets are added, phase by phase.
 */
object NativeSupport {
    /** Widget-level keys the native layout handles (position, size, layering, flow, rules, style rules). */
    private val WIDGET_KEYS = setOf("id", "name", "type", "x", "y", "w", "h", "z", "auto_height", "flow", "show_when", "when_hidden", "style", "style_rules", "options")
    private val STYLE_KEYS = setOf("size", "weight", "color", "opacity", "align", "italic", "uppercase", "letter_spacing", "line_height", "font")
    private val PANE_KEYS = setOf("schema_version", "id", "name", "description", "canvas", "background", "theme", "own_background", "brightness", "widgets", "photo_background", "motion", "burn_in_saver")   // motion: PaneView fades natively (fadeMs); burn_in_saver: PaneDrift

    /** Phase 1a: type -> the options it handles natively. Widgets whose text follows formatting rules (entity values, people, lights,
     *  warnings, rings, messages) come next, each with a picture comparison first, so they stay on the web player until then. */
    private val OPTIONS: Map<String, Set<String>> = mapOf(
        "clock" to setOf("format", "hide_meridiem", "show_seconds", "timezone", "face", "card_colors", "second_timezone", "second_label", "plain_line"),
        "date" to setOf("format", "day_offset", "prefix", "timezone", "card_colors", "show_week"),
        "text" to setOf("text"),
        "message" to setOf("lines", "rotate_minutes", "prefix", "suffix", "tail", "bubble_color"),
        "status_summary" to setOf("hide_when_ok", "ok_text", "max_items", "stale_days"),
        "entity_value" to setOf("attribute", "format", "decimals", "thousands_separator", "raw_state", "duration_unit", "unit", "label", "show_label", "icon", "look", "radius", "show_icon", "keep_line_breaks"),
        "people" to setOf("avatar_size", "show_avatar"),
        "lights_summary" to setOf("show_dots"),
        "video" to setOf("media", "sources"),
        "camera" to setOf("look", "radius", "label", "fit", "live", "when_off"),
        "ha_dashboard" to PaneDashboard.OPTIONS,
        "ha_card" to PaneDashboard.CARD_OPTIONS,
        "now_playing" to setOf("style", "layout", "show_art", "paused_timeout_minutes", "idle_text", "cd_case"),
        "news" to setOf("max_stories", "rotate_minutes", "same_size", "show_source", "keywords", "max_headline_chars", "max_age_hours"),
        "rss" to setOf("url", "refresh_minutes", "max_stories", "max_headline_chars", "skip_teasers", "show_summary", "show_source", "show_time"),
        "countdown" to setOf("target", "label", "style", "match", "hide_when_done", "done_text"),
        "table" to setOf("columns", "max_rows", "show_header"),
        "flights" to setOf("look", "units", "max_flights", "labels", "radius_km", "empty_text"),
        "slideshow" to setOf("folder", "interval_s", "shuffle", "fit", "fade", "photo"),
        "weather" to setOf("layout", "day_offset", "show", "icon"),
        "calendar_agenda" to setOf("view", "day_offset", "days", "show_all_day", "skip", "max_items", "hide_when_empty", "empty_text", "time_style",
            "week_start", "face", "cell", "cell_items", "color_mode", "calendar_colors", "agenda_side", "agenda_width", "week_numbers", "grid_lines"),
        "todo_list" to setOf("max_items", "hide_when_empty", "bullets"),
        "sports" to setOf("layout", "max_games", "game_day_only", "show_next", "show_logos", "verbose_text", "head_top", "show_series"),
        "progress_ring" to setOf("min", "max", "label", "warn_below", "warn_above", "crit_below", "crit_above"),
        "divider" to setOf("thickness", "style", "radius", "fill", "fill_opacity"),
        "icon" to setOf("icon"),
        "image" to setOf("asset", "media", "url", "fit", "refresh_s"),
        "sparkles" to setOf("count", "min_size", "max_size", "palette", "colors", "stars", "star_min_size", "star_max_size", "star_palette",
            "star_colors", "change", "twinkle", "whole_screen", "keep_middle", "shape"),
        "petals" to setOf("count", "min_size", "max_size", "palette", "colors", "motion", "speed", "opacity"),
        "weather_particles" to setOf("effect", "amount", "speed", "slant", "lightning", "color", "opacity", "ground", "blowing", "hemisphere", "sway", "frost"),
        "radar" to setOf("source", "url", "grayscale", "anchor", "frame", "radius", "border", "dim", "fit", "show_updated", "updated_text", "label", "refresh_s",
            "zoom", "map", "show_home", "show_scale", "animate"),
        "art_pond" to setOf("set", "pieces", "clusters", "per_cluster", "accents", "edge", "size", "depth", "change"),
        "moon" to setOf("look", "layout", "show_name", "show_percent", "show_next", "show_rise", "hemisphere"),
        "ascii_art" to setOf("show", "art", "text", "look", "scanlines", "cursor", "fit", "format"),
    )
    /** Options whose other values are not native yet (a clock with style "analog" is drawn by the web player for now). */
    private val ONLY: Map<Pair<String, String>, Set<Any?>> = mapOf(
        ("clock" to "style") to setOf(null, "digital", "analog", "alarm", "bars", "words", "flip"),
        ("clock" to "orientation") to setOf(null, "horizontal", "stacked", "sideways"),
        ("date" to "cards") to setOf(null, "none", "stack", "big", "row"),
        ("text" to "fit") to setOf(null, "none", "wrap", "shrink"),
        ("message" to "look") to setOf(null, "plain", "bubble", "thought"),
        ("entity_value" to "look") to setOf(null, "plain", "tile", "chip"),
        ("weather" to "layout") to setOf(null, "line", "stacked"),
        ("weather" to "icon") to setOf(null, "none", "chibi"),   // chibi: stacked only (checked below)
        ("calendar_agenda" to "view") to setOf(null, "list", "month", "two_weeks", "week"),
        ("calendar_agenda" to "face") to setOf(null, "plain", "poster"),
        ("calendar_agenda" to "cell") to setOf(null, "dots", "titles"),
        ("sports" to "layout") to setOf("line", "rows", "box"),
        ("now_playing" to "style") to setOf(null, "card", "vinyl", "cd"),
        ("now_playing" to "layout") to setOf(null, "side", "stacked"),
        ("divider" to "look") to setOf(null, "line", "box"),
        ("flights" to "look") to setOf(null, "overhead", "radar", "board"),
        ("radar" to "fit") to setOf(null, "cover", "contain"),
        ("radar" to "frame") to setOf(null, "rounded", "square", "circle", "none"),
        ("radar" to "anchor") to setOf(null, "center", "top", "bottom"),
        ("radar" to "source") to setOf(null, "entity", "url", "live_map"),
        ("radar" to "map") to setOf(null, "dark", "light"),
        ("radar" to "animate") to setOf(null, "presence", "on", "off"),
    )
    /** Every style a widget can wear: its own, and its own with each style rule's changes on top. */
    fun stylesOf(w: Map<String, Any?>): List<Map<String, Any?>> =
        listOf(w["style"].obj()) + w["style_rules"].list().map { w["style"].obj() + it.obj()["style"].obj() }

    /** Every style a widget's text is drawn in, with the fonts some widgets always use (ascii_art: JetBrains Mono), for fetching fonts. */
    fun fontsOf(w: Map<String, Any?>): List<Map<String, Any?>> =
        PaneExtras.fontsOf(w) ?: when {
            w.str("type") == "ascii_art" -> listOf(PaneAscii.MONO)
            // the poster calendar: Arimo (bold numbers) unless the widget has its own font
            w.str("type") == "calendar_agenda" && w["options"].obj().str("face") == "poster" ->
                stylesOf(w).flatMap { st -> (if (st.str("font") == null) st + ("font" to "arimo") else st).let { listOf(it, it + ("weight" to 700.0), it + ("weight" to 400.0)) } }
            // flip cards: bold, in Arimo unless the widget has its own font
            (w.str("type") == "clock" && w["options"].obj().str("style") == "flip") || (w.str("type") == "date" && (w["options"].obj().str("cards") ?: "none") != "none") ->
                stylesOf(w).map { st -> (if (st.str("font") == null) st + ("font" to "arimo") else st) + ("weight" to 700.0) }
            // weather's detail_font: the small lines in their own font
            w.str("type") == "weather" && w["options"].obj().str("detail_font") != null ->
                stylesOf(w).let { st -> st + st.map { it + ("font" to w["options"].obj().str("detail_font")) } }
            else -> stylesOf(w)
        }

    /** Style settings a widget's own drawing would not follow the player in (ascii_art's <pre> inherits these, and they would bend the art). */
    private val STYLE_NOT: Map<String, Set<String>> = mapOf("ascii_art" to setOf("italic", "uppercase", "letter_spacing"))

    /**
     * Fonts: the player's default and "system-sans" (system-ui, which the mirror's browser engine draws in Android's own Roboto, like
     * the native pane), and the bundled fonts Home Assistant serves as .ttf ([fonts], PaneFonts). Without that list (an older
     * integration) only the first two. "system-serif" and "system-mono" are not in: which face the engine picks for them is unchecked.
     */
    fun fontProblem(style: Map<String, Any?>, fonts: PaneFonts?): String? {
        val font = style.str("font") ?: PaneExtras.DEFAULT_FONT
        val weight = (style["weight"] as? Double)?.toInt() ?: (style["weight"] as? String)?.toIntOrNull() ?: 400
        if (fonts == null) return if (font == null || font in setOf("system-sans", "system-serif", "system-mono")) null else "font '$font'"
        return fonts.resolve(font, weight, style.bool("italic")).problem
    }

    /** A reason the pane as a whole can't be drawn natively (its own settings or theme), whatever its widgets are. */
    private fun paneLevel(pane: Map<String, Any?>): String? {
        (pane.keys - PANE_KEYS).firstOrNull()?.let { return "pane setting '$it'" }
        // the native layout is built for the tall 1080 x 1920 canvas; a wide 1920 x 1080 pane (public PR #45) goes to the web player
        val canvas = pane["canvas"].obj()
        val cw = (canvas["width"] as? Number)?.toInt() ?: 1080
        val ch = (canvas["height"] as? Number)?.toInt() ?: 1920
        if (cw != 1080 || ch != 1920) return "a wide pane (${cw}x$ch)"
        if (pane["theme"] != null && pane.str("theme") !in setOf("moss", "cream", "creamnight", "midnight", "paper", "slate")) return "theme '${pane["theme"]}'"
        return null
    }

    /** null when the pane can be drawn natively, every widget exactly, else the first reason it cannot (for the diary and tests). */
    fun problem(pane: Map<String, Any?>, fonts: PaneFonts? = null): String? {
        paneLevel(pane)?.let { return it }
        for (w in pane["widgets"].list().map { it.obj() }) widgetProblem(w, fonts)?.let { return it }
        return null
    }

    /**
     * What the native renderer asks (Nov 28: native by default, the browser only for some things): null when the pane can be shown
     * natively, with each widget the native code can't draw exactly going in a browser box over its spot (PaneIsland). Only a pane
     * setting, or a widget that can't go in a box (its height follows its content, which a box can't tell the native layout), still
     * sends the whole pane to the web player.
     */
    fun paneProblem(pane: Map<String, Any?>, fonts: PaneFonts? = null): String? {
        paneLevel(pane)?.let { return it }
        for (w in pane["widgets"].list().map { it.obj() }) {
            val why = widgetProblem(w, fonts) ?: continue
            if (!islandable(w)) return "$why, and its height follows its content, so it can't go in a browser box"
        }
        return null
    }

    /** Can this widget be drawn in a browser box (a fixed box: its height must not follow its content)? */
    fun islandable(w: Map<String, Any?>): Boolean = !w.bool("auto_height")

    /** The widgets of [pane] that go in browser boxes: id -> reason. */
    fun islands(pane: Map<String, Any?>, fonts: PaneFonts? = null): Map<String, String> =
        pane["widgets"].list().map { it.obj() }.mapNotNull { w -> widgetProblem(w, fonts)?.let { (w.str("id") ?: "?") to it } }.toMap()

    /** null when this widget can be drawn natively exactly like the player, else why not. */
    fun widgetProblem(w: Map<String, Any?>, fonts: PaneFonts? = null): String? {
        val type = w.str("type") ?: return "a widget without a type"
        val allowed = (OPTIONS[type]?.plus(PaneExtras.MORE_OPTIONS[type] ?: emptySet()) ?: PaneExtras.OPTIONS[type]) ?: return "widget type '$type'"
        (w.keys - WIDGET_KEYS).firstOrNull()?.let { return "$type: setting '$it'" }
        (w["style"].obj().keys - STYLE_KEYS).firstOrNull()?.let { return "$type: style '$it'" }
        for (st in fontsOf(w)) fontProblem(st, fonts)?.let { return "$type: $it" }
        STYLE_NOT[type]?.let { no -> stylesOf(w).flatMap { st -> st.filter { (k, v) -> k in no && v != null && v != false && v != 0.0 }.keys }.firstOrNull()?.let { return "$type: style '$it'" } }
        if (w["style_rules"].list().any { "icon" in it.obj()["style"].obj() } && type !in setOf("icon", "entity_value")) return "$type: a style rule that changes the icon"
        if (type == "video" && (w["options"].obj().str("media") == null || w["options"].obj()["sources"].list().isNotEmpty())) return "video: files from the assets folder"
        PaneExtras.problem(w)?.let { return it }
        if (type == "ha_dashboard") PaneDashboard.problem(w)?.let { return it }
        if (type == "ha_card") PaneDashboard.cardProblem(w)?.let { return it }
        // the player gives a chibi icon its size only in the stacked layout
        if (type == "weather" && w["options"].obj().str("icon") == "chibi" && w["options"].obj().str("layout") != "stacked") return "weather: icon 'chibi' in a line"
        for ((k, v) in w["options"].obj()) {
            val only = PaneExtras.ONLY[type to k] ?: ONLY[type to k]
            if (k !in allowed && only == null) return "$type: option '$k'"
            only?.let { ok -> if (v !in ok) return "$type: $k '$v'" }
        }
        return null
    }
}
