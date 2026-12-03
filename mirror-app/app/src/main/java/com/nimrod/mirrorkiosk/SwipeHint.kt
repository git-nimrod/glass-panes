package com.nimrod.mirrorkiosk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/**
 * The sign that a swipe was taken, shown at once (the new pane may take a moment): a rounded chevron in a soft dark disc at the side
 * the hand moved to, which drifts that way and fades. Drawn here (not a text arrow, whose shape depends on the font), above the
 * pane. [dir] is "left", "right", "up" or "down" as the person sees it. Setting "swipe_arrows" switches it off.
 */
class SwipeHint(context: Context, private val dir: String) : View(context) {
    private val dp = context.resources.displayMetrics.density
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 16, 16, 20) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 255, 255, 255); style = Paint.Style.STROKE
        strokeWidth = 7 * dp; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        c.drawCircle(cx, cy, minOf(cx, cy), disc)
        // a chevron pointing right, turned to the swipe's direction: 16 dp deep, 34 dp tall, a little past the centre so it looks centred
        val deep = 16 * dp; val half = 17 * dp
        path.rewind()
        path.moveTo(cx - deep / 2 + 2 * dp, cy - half)
        path.lineTo(cx + deep / 2 + 2 * dp, cy)
        path.lineTo(cx - deep / 2 + 2 * dp, cy + half)
        c.save()
        c.rotate(when (dir) { "left" -> 180f; "up" -> 270f; "down" -> 90f; else -> 0f }, cx, cy)
        c.drawPath(path, line)
        c.restore()
    }

    companion object {
        /** Show the sign for [dir] over [root] for a moment. Main thread. */
        fun show(root: FrameLayout, dir: String) {
            val ctx = root.context
            val dp = ctx.resources.displayMetrics.density
            val v = SwipeHint(ctx, dir)
            val size = (112 * dp).toInt(); val inset = (56 * dp).toInt()
            val lp = FrameLayout.LayoutParams(size, size, when (dir) {
                "left" -> Gravity.START or Gravity.CENTER_VERTICAL
                "right" -> Gravity.END or Gravity.CENTER_VERTICAL
                "up" -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                else -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }).apply { setMargins(inset, inset, inset, inset) }
            val dx = when (dir) { "left" -> -1f; "right" -> 1f; else -> 0f } * 36 * dp
            val dy = when (dir) { "up" -> -1f; "down" -> 1f; else -> 0f } * 36 * dp
            v.alpha = 0f; v.scaleX = 0.8f; v.scaleY = 0.8f
            v.translationX = -dx / 2; v.translationY = -dy / 2
            root.addView(v, lp)
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f).setDuration(140)
                .setInterpolator(DecelerateInterpolator()).withEndAction {
                    v.animate().alpha(0f).translationX(dx).translationY(dy).setStartDelay(260).setDuration(360)
                        .setInterpolator(DecelerateInterpolator()).withEndAction { root.removeView(v) }.start()
                }.start()
        }
    }
}
