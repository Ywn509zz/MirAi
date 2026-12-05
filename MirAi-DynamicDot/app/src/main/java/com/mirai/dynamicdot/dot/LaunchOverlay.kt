package com.mirai.dynamicdot.dot

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.Gravity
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
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "MirAiLaunch"
            forceHardware(this)
        }
        try { wm.addView(v, lp) } catch (t: Throwable) { launch(); return }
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

    /**
     * Fermeture d'une app qui a une activité en cours : sa fenêtre (figurée par une forme noire avec son icône)
     * rentre dans le Dot, puis le Dot rebondit en l'avalant, comme sur iOS.
     */
    fun closeInto(to: RectF, icon: Drawable?, shot: android.graphics.Bitmap?, home: android.graphics.Bitmap? = null, onEnd: () -> Unit) {
        val screen = wm.maximumWindowMetrics.bounds
        val full = RectF(0f, 0f, screen.width().toFloat(), screen.height().toFloat())
        // l'image de l'app (capturée au moment où on la quitte) rétrécit jusqu'au Dot, comme sur iOS
        // derrière : l'écran d'accueil figé, qui cache l'animation de fermeture du launcher (sinon l'app
        // rétrécissait deux fois : dans le Dot et vers son icône)
        val v = Shape(ctx, to, full, if (shot != null) null else icon, shot, home).apply { t = 1f }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "MirAiLaunch"
            forceHardware(this)
        }
        try { wm.addView(v, lp) } catch (t: Throwable) { onEnd(); return }
        val anim = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 420
            interpolator = PathInterpolator(0.35f, 0f, 0.15f, 1f)
            addUpdateListener { v.t = it.animatedValue as Float; v.invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    onEnd()
                    v.animate().alpha(0f).setDuration(90).withEndAction { try { wm.removeView(v) } catch (_: Throwable) {} }.start()
                }
            })
        }
        v.post { anim.start() }
    }

    private class Shape(ctx: Context, val from: RectF, val to: RectF, val icon: Drawable?, val shot: android.graphics.Bitmap? = null,
                        val home: android.graphics.Bitmap? = null) : View(ctx) {
        private val full = RectF()
        var t = 0f
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
        private val bp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val clip = android.graphics.Path()
        private val r = RectF()
        private val density = ctx.resources.displayMetrics.density
        override fun onDraw(c: Canvas) {
            r.set(from.left + (to.left - from.left) * t, from.top + (to.top - from.top) * t,
                from.right + (to.right - from.right) * t, from.bottom + (to.bottom - from.bottom) * t)
            val rad = from.height() / 2f + (40f * density - from.height() / 2f) * t
            home?.let { full.set(0f, 0f, width.toFloat(), height.toFloat()); bp.alpha = 255; c.drawBitmap(it, null, full, bp) }
            // image matérielle : seulement si le dessin est accéléré (sinon SystemUI plantait)
            val img = shot?.takeIf { c.isHardwareAccelerated || it.config != android.graphics.Bitmap.Config.HARDWARE }
            if (img != null) {
                // l'app elle-même, qui s'efface en devenant petite (elle se fond dans le Dot noir)
                clip.reset(); clip.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW)
                c.save(); c.clipPath(clip)
                p.alpha = 255; c.drawRect(r, p)
                bp.alpha = (255 * ((t - 0.08f) / 0.5f).coerceIn(0f, 1f)).toInt()
                c.drawBitmap(img, null, r, bp)
                c.restore()
                return
            }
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
