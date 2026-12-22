package com.nimrod.mirrorkiosk.pane

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.view.ViewGroup

/**
 * Room for the soft glows. A glow is drawn in software (LAYER_TYPE_SOFTWARE), into a picture exactly as big as its view, and every
 * parent may cut it off at its own edge too. A glow around something that fills its view therefore came out with flat sides. So a
 * glowing view is made [room] px bigger on every side, with a margin of the same size below zero: it takes up the same space as
 * before, and its parents are told not to cut ([open]).
 */
object PaneGlow {
    /** The px a shadow of [radius] reaches. Android's blur has a sigma of radius x 0.577 + 0.5; it is as good as gone after 3 sigma. */
    fun room(radius: Float): Int = if (radius <= 0f) 0 else Math.ceil(3 * (radius * 0.57735 + 0.5)).toInt()

    /** Lets what is inside these boxes be drawn past their edges. */
    fun open(vararg boxes: ViewGroup) = boxes.forEach { it.clipChildren = false; it.clipToPadding = false }

    /** Makes [lp] (whose size already includes the room) take the space it took without it. */
    fun <T : ViewGroup.MarginLayoutParams> around(lp: T, room: Int): T = lp.apply {
        setMargins(leftMargin - room, topMargin - room, rightMargin - room, bottomMargin - room)
    }

    private const val ART = 24
    private const val ROOM = 6
    private const val REACH = 2
    /** How much bigger than the cover its [halo] is drawn. */
    const val HALO = (ART + ROOM * 2f) / ART

    /**
     * The light behind the album art, as widgets.js artGlow makes it: the cover in 24 x 24 dots with 6 empty dots around it, smeared
     * twice (both use the same numbers). The cover merely scaled up had a hard edge: a see-through frame lying over the label above. No blur
     * filter: that would cost an offscreen surface. Drawn [HALO] times the cover's size it fades to nothing before its own edge. Made once per cover, off the main thread.
     */
    fun halo(cover: Bitmap): Bitmap {
        val n = ART + ROOM * 2
        val side = minOf(cover.width, cover.height)
        val x0 = (cover.width - side) / 2; val y0 = (cover.height - side) / 2
        var from = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        Canvas(from).drawBitmap(cover, Rect(x0, y0, x0 + side, y0 + side), Rect(ROOM, ROOM, ROOM + ART, ROOM + ART), Paint(Paint.FILTER_BITMAP_FLAG))
        val across = REACH * 2 + 1
        val add = Paint().apply { alpha = Math.round(255f / (across * across)); xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
        repeat(2) {
            val to = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            val c = Canvas(to)
            for (y in -REACH..REACH) for (x in -REACH..REACH) c.drawBitmap(from, x.toFloat(), y.toFloat(), add)
            from.recycle()
            from = to
        }
        return from
    }
}
