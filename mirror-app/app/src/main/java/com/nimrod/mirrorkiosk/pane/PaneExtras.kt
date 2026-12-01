package com.nimrod.mirrorkiosk.pane

import android.content.Context

/**
 * What a build of the app adds to the native pane on top of the public widgets: its own widget types, more options for the public
 * ones, and their fonts. The public app adds nothing; a build that has its own player widgets replaces this one file, so its widgets
 * stay apart from the public code.
 */
object PaneExtras {
    /** The font a widget without one is drawn in (null: the player's default, Android's own Roboto via system-ui). */
    val DEFAULT_FONT: String? = null
    /** More date formats (name -> pattern, as in PaneText.DATE_FORMATS). */
    val DATE_FORMATS: Map<String, String> = emptyMap()
    /** Widget types this build adds -> the options it handles. */
    val OPTIONS: Map<String, Set<String>> = emptyMap()
    /** Public widget types -> more options this build handles for them. */
    val MORE_OPTIONS: Map<String, Set<String>> = emptyMap()
    /** Options with only some values handled (these win over the public list). */
    val ONLY: Map<Pair<String, String>, Set<Any?>> = emptyMap()
    /** The widget, when this build draws it (its own types, or a public type it draws its own way); null: the public code draws it. */
    fun make(ctx: Context, w: Map<String, Any?>, host: PaneView): PaneView.Native? = null
    /** A reason this build cannot draw [w] exactly (checked after the public rules); null: nothing more to say. */
    fun problem(w: Map<String, Any?>): String? = null
    /** The styles a widget's text is drawn in when this build knows better (for fetching fonts); null: the public rule. */
    fun fontsOf(w: Map<String, Any?>): List<Map<String, Any?>>? = null
}
