package com.nimrod.mirrorkiosk.pane

/**
 * The web player's bundled fonts for the native pane. Home Assistant serves them as plain .ttf files made from the player's own
 * .woff2 fonts (scripts/make_native_fonts.py), listed in /glass_panes/player/fonts/native/native.json:
 *   stacks: style.font id -> CSS families (the player's FONTS), faces: CSS family -> [{min, max, style, files: {weight: file}}].
 *
 * [resolve] picks the face the browser picks (CSS Fonts 4 font matching: style first, then weight) and says which file draws it.
 * Anything the browser would do differently from a plain file (fake a bold or an italic, a weight with no file) is a problem, so
 * the pane stays on the web player. Pure: the files are fetched and turned into Typefaces elsewhere (NativePaneHost, PaneView).
 */
class PaneFonts(manifest: Map<String, Any?>) {
    class Face(val min: Int, val max: Int, val italic: Boolean, val files: Map<Int, String>)

    /** What draws a piece of text: Android's own Roboto ([file] null), or a font file. [problem] set = the web player must draw it. */
    data class Choice(val file: String?, val problem: String? = null)

    private val stacks: Map<String, List<String>> = manifest["stacks"].obj().mapValues { (_, v) -> v.list().mapNotNull { it as? String } }
    private val faces: Map<String, List<Face>> = manifest["faces"].obj().mapValues { (_, v) ->
        v.list().map { it.obj() }.map { f ->
            Face((f.num("min") ?: 400.0).toInt(), (f.num("max") ?: 400.0).toInt(), f.str("style") == "italic",
                f["files"].obj().mapNotNull { (k, file) -> k.toIntOrNull()?.let { w -> (file as? String)?.let { w to it } } }.toMap())
        }
    }

    private val cover: Map<String, List<IntArray>> = manifest["cover"].obj().mapValues { (_, v) ->
        v.list().mapNotNull { r -> (r as? List<*>)?.let { intArrayOf((it[0] as Double).toInt(), (it[1] as Double).toInt()) } }
    }

    /** A short name for this list of fonts: downloads are kept per list, so a changed font is fetched again. */
    val version: String = Integer.toHexString(manifest.toString().hashCode())

    /** Does [file] have the character [cp]? (Unknown files: assume yes.) */
    fun covers(file: String, cp: Int): Boolean = cover[file]?.any { cp >= it[0] && cp <= it[1] } ?: true

    /**
     * A character the font lacks: the browser takes it from the next family in the stack, Android from Roboto. They agree only when
     * the next family is system-ui or sans-serif (the browser draws those in Roboto too).
     */
    fun fallsBackToRoboto(fontArg: String?): Boolean {
        val font = fontArg ?: PaneExtras.DEFAULT_FONT
        val stack = stacks[font ?: ""] ?: listOf("gp-$font", "system-ui")
        // the families after the first, in turn: a bundled one or another generic family draws the character itself; a named family
        // the mirror does not have is skipped, except Android's own names for its sans-serif (Helvetica, Arial ...), which are Roboto
        for (f in stack.drop(1)) {
            val n = f.lowercase()
            if (n in setOf("system-ui", "sans-serif") || n in SANS_ALIASES) return true
            if (faces.containsKey(f) || n in setOf("serif", "monospace", "ui-monospace", "cursive", "fantasy")) return false
        }
        return false
    }
    private val SANS_ALIASES = setOf("helvetica", "arial", "tahoma", "verdana")

    /** Every file the manifest names (to clean out old downloads). */
    val allFiles: Set<String> get() = faces.values.flatten().flatMap { it.files.values }.toSet()

    fun resolve(fontArg: String?, weight: Int, italic: Boolean): Choice {
        val font = fontArg ?: PaneExtras.DEFAULT_FONT
        // the player's default, and "system-sans": system-ui, which the browser engine draws in Android's own Roboto too
        // system-serif and system-mono: Android's own serif (Noto Serif; Georgia and Times are its names for it) and monospace
        // (Droid Sans Mono; Menlo and Consolas are not on the mirror), which the browser engine draws too (PaneLook.typeface)
        if (font == null || font == "system-sans" || font == "system-serif" || font == "system-mono") return Choice(null)
        val stack = stacks[font] ?: listOf("gp-$font", "system-ui", "sans-serif")
        val family = stack.firstOrNull() ?: return Choice(null, "font '$font'")
        val list = faces[family] ?: return Choice(null, "font '$font' (no file for $family)")
        val styled = list.filter { it.italic == italic }
        if (styled.isEmpty()) return Choice(null, "font '$font' ${if (italic) "italic" else "upright"} (the browser would fake it)")
        val (face, w) = match(styled, weight)
        if (weight >= 600 && w < 600) return Choice(null, "font '$font' weight $weight (the browser would fake bold)")
        // one static file declared for a range of weights (font-weight: 100 900): the browser draws every weight in it, unchanged
        val file = face.files[w] ?: face.files.values.singleOrNull()?.takeIf { face.min < face.max }
            ?: return Choice(null, "font '$font' weight $w (no file at that weight)")
        return Choice(file)
    }

    companion object {
        /**
         * CSS Fonts 4, font-weight matching: a face whose range holds the weight wins; otherwise, for 400 to 500 look up to 500, then
         * down, then up; below 400 look down, then up; above 500 look up, then down. Returns the face and the weight it is drawn at.
         */
        fun match(list: List<Face>, want: Int): Pair<Face, Int> {
            list.firstOrNull { want in it.min..it.max }?.let { return it to want }
            val below = list.filter { it.max < want }.maxByOrNull { it.max }?.let { it to it.max }
            val above = list.filter { it.min > want }.minByOrNull { it.min }?.let { it to it.min }
            return when {
                want in 400..500 -> list.filter { it.min > want && it.min <= 500 }.minByOrNull { it.min }?.let { it to it.min } ?: below ?: above!!
                want < 400 -> below ?: above!!
                else -> above ?: below!!
            }
        }
    }
}
