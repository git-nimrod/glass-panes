package com.nimrod.mirrorkiosk.pane

import android.graphics.Color
import android.graphics.Typeface

/**
 * Colours and fonts of the native pane, matching the player's player.css (the default tokens) and themes.js (the six themes).
 * Fonts: the first version uses Android's own Roboto in the weight asked for (the bundled web fonts are .woff2, which Android 6 can't
 * read; turning them into .ttf is a later step). Pure apart from Color/Typeface.
 */
object PaneLook {
    /** The colour tokens a style's `color` may name, per theme ("" = no theme, the player's defaults). */
    private val BASE = mapOf("fg" to "#f2f2f2", "dim" to "#8a8a8a", "faint" to "#5f5f5f", "accent" to "#6fb4ff", "warn" to "#ffb347", "good" to "#5fd38d", "bad" to "#ff6b6b")
    private val THEMES = mapOf(
        "moss" to mapOf("bg" to "#1f2a1c", "fg" to "#e6ecd8", "dim" to "#a3b08f", "faint" to "#7f8d6c", "accent" to "#b5c96a"),
        "cream" to mapOf("bg" to "#f3efe0", "fg" to "#2b2a24", "dim" to "#625e50", "faint" to "#8a8678", "accent" to "#3f6b3a", "warn" to "#955400", "good" to "#2f6b3f", "bad" to "#b3261e"),
        "creamnight" to mapOf("bg" to "#0d0b08", "fg" to "#efe8d2", "dim" to "#b9b093", "faint" to "#8c8570", "accent" to "#c9b36a"),
        "midnight" to mapOf("bg" to "#0b1220", "fg" to "#e8edf7", "dim" to "#93a0b8", "faint" to "#66728a", "accent" to "#7aa8ff"),
        "paper" to mapOf("bg" to "#faf8f3", "fg" to "#141414", "dim" to "#55524b", "faint" to "#85817a", "accent" to "#8b1e1e", "warn" to "#8a5300", "good" to "#1e6b3a", "bad" to "#a61b1b"),
        "slate" to mapOf("bg" to "#2b3138", "fg" to "#eceff2", "dim" to "#a0a9b3", "faint" to "#7b8590", "accent" to "#5fb3b3"),
    )

    /** A theme's tokens over the defaults (a theme without its own warn/good/bad keeps the defaults, as in themes.js). */
    fun tokens(theme: String?): Map<String, String> = BASE + (THEMES[theme] ?: emptyMap()).filterKeys { it != "bg" }

    /** The stage's background: the theme's own unless the pane keeps its own (own_background, true black on a mirror). */
    fun background(pane: Map<String, Any?>): Int {
        val t = THEMES[pane.str("theme")]
        val hex = if (t != null && pane["own_background"] != true) t.getValue("bg") else pane.str("background") ?: "#000000"
        return parse(hex) ?: Color.BLACK
    }

    /** A style colour: a token name, or #rrggbb / #rgb. Unknown or missing: the theme's fg. */
    fun color(value: Any?, tokens: Map<String, String>): Int {
        val v = value as? String
        return parse(tokens[v] ?: v) ?: parse(tokens.getValue("fg"))!!
    }

    fun parse(hex: String?): Int? {
        val h = hex?.trim() ?: return null
        if (!h.startsWith("#")) return null
        val full = when (h.length) { 4 -> "#" + h.substring(1).map { "$it$it" }.joinToString(""); 7, 9 -> h; else -> return null }
        return try { Color.parseColor(full) } catch (e: IllegalArgumentException) { null }
    }

    /** Roboto as the browser engine draws it (Regular under 600, Bold from 600), or serif/mono. */
    fun typeface(font: String?, weight: Any?, italic: Boolean): Typeface {
        val w = (weight as? Double)?.toInt() ?: (weight as? String)?.toIntOrNull() ?: 400
        val style = if (italic) Typeface.ITALIC else Typeface.NORMAL
        return when (font) {
            "system-serif" -> Typeface.create(Typeface.SERIF, if (w >= 600) style or Typeface.BOLD else style)
            "system-mono" -> Typeface.create(Typeface.MONOSPACE, if (w >= 600) style or Typeface.BOLD else style)
            // Android's own Roboto exactly as the mirror's browser engine draws it (measured with the screen capture, Nov 2026): it finds
            // only Roboto Regular and Bold in the family, so every weight under 600 is Regular (a "light" 200 or 300 too) and 600 up is
            // Bold. Thin and Light looked lighter than the web player, and small labels at weight 200 were hard to read.
            else -> Typeface.create("sans-serif", if (w >= 600) style or Typeface.BOLD else style)
        }
    }

    /**
     * CSS puts a line's text in the middle of its line box: half of (line height minus the font's ascent plus descent) goes above it,
     * so with a line height below the font's own (the clock's 1.0) the text starts ABOVE the box. Android's TextView starts at the box.
     * All in px; ascent and descent as positive numbers.
     */
    fun halfLeading(lineBoxPx: Float, ascent: Float, descent: Float): Float = (lineBoxPx - (ascent + descent)) / 2f

    /**
     * Where the player's icon starts in its widget: an inline picture with `vertical-align: middle` (icons.js iconNode) has its middle
     * half an x-height above the baseline of the widget's line (CSS 2.1, 10.8.1). If that would start above the line box, the line
     * box grows instead, so it never starts above 0.
     */
    fun iconTop(fontPx: Float, lineHeight: Float, ascent: Float, descent: Float, xHeight: Float, size: Float): Float =
        maxOf(0f, halfLeading(lineHeight * fontPx, ascent, descent) + ascent - xHeight / 2f - size / 2f)

    /**
     * The greys player.css hardcodes and themes.js re-derives from the theme: tracks (ring and dot backgrounds: the theme's text at 16%),
     * the avatar ring (line2) and the avatar letter. ARGB.
     */
    fun extra(theme: String?): Map<String, Int> {
        val t = THEMES[theme]
        if (t == null) return mapOf("track" to parse("#2a2a2a")!!, "ring_track" to parse("#262626")!!, "line2" to parse("#444444")!!, "avatar" to parse("#dddddd")!!,
            "rule" to parse("#46423c")!!, "strong" to parse("#e8e8e8")!!, "soft" to parse("#9a9a9a")!!, "line" to parse("#555555")!!, "src" to parse("#6c6c6c")!!)
        val fg = parse(t.getValue("fg"))!!
        val faded = (fg and 0x00FFFFFF) or (Math.round(0.16f * 255) shl 24)
        return mapOf("track" to faded, "ring_track" to faded, "line2" to parse(t.getValue("faint"))!!, "avatar" to fg,
            "rule" to ((fg and 0x00FFFFFF) or (Math.round(0.22f * 255) shl 24)), "strong" to fg, "soft" to parse(t.getValue("dim"))!!,
            "line" to parse(t.getValue("faint"))!!, "src" to parse(t.getValue("faint"))!!)
    }

    /** The player's default line heights per widget type (engine.js LINE_HEIGHT), else 1.3. */
    fun lineHeight(type: String?, style: Map<String, Any?>): Float =
        (style.num("line_height") ?: mapOf("clock" to 1.0, "date" to 1.2, "message" to 1.25, "entity_value" to 1.1, "text" to 1.15)[type] ?: 1.3).toFloat()
}
