package com.mirai.dynamicdot.dot

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator

/**
 * Ouverture d'une app depuis le Dot, comme sur iOS : une forme noire sort du Dot et grandit jusqu'à
 * remplir l'écran (icône de l'app au centre), l'app s'ouvre dessous, puis la forme s'efface.
 * Android ignore les animations d'ouverture demandées par SystemUI sur One UI : on la dessine nous-mêmes.
 */
class LaunchOverlay(private val ctx: Context, private val wm: WindowManager, private val type: Int) {

    fun play(from: RectF, icon: Drawable?, launch: () -> Unit) {
        val screen = wm.maximumWindowMetrics.bounds
        val v = Shape(ctx, from, RectF(0f, 0f, screen.width().toFloat(), screen.height().toFloat()), icon)
        try { wm.addView(v, overlayParams(type, "MirAiLaunch")) } catch (t: Throwable) { launch(); return }
        var launched = false
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 640
            // départ doux, longue arrivée : on voit la forme sortir du Dot puis s'étirer jusqu'aux bords
            interpolator = PathInterpolator(0.45f, 0f, 0.12f, 1f)
            addUpdateListener {
                v.t = it.animatedValue as Float; v.invalidate()
                // l'app démarre quand la forme a presque couvert l'écran : la lancer plus tôt faisait saccader l'animation
                // (l'app et l'animation se disputaient le processeur)
                if (!launched && it.animatedFraction > 0.8f) { launched = true; launch() }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    v.animate().alpha(0f).setStartDelay(260).setDuration(240).withEndAction {
                        try { wm.removeView(v) } catch (_: Throwable) {}
                    }.start()
                }
            })
        }
        // on attend que la fenêtre soit à l'écran pour démarrer : sinon les premières images sautent
        v.post { anim.start() }
    }

    private class Shape(ctx: Context, val from: RectF, val to: RectF, val icon: Drawable?) : View(ctx) {
        var t = 0f
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
        private val r = RectF()
        private val density = ctx.resources.displayMetrics.density
        override fun onDraw(c: Canvas) {
            r.set(from.left + (to.left - from.left) * t, from.top + (to.top - from.top) * t,
                from.right + (to.right - from.right) * t, from.bottom + (to.bottom - from.bottom) * t)
            val rad = from.height() / 2f + (40f * density - from.height() / 2f) * t
            c.drawRoundRect(r, rad, rad, p)
            icon?.let { d ->
                val s = (30f + 34f * t) * density
                val cx = r.centerX(); val cy = r.centerY()
                d.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
                d.alpha = (255 * (1f - (t - 0.75f).coerceAtLeast(0f) / 0.25f)).toInt().coerceIn(0, 255)
                d.draw(c)
            }
        }
    }
}
