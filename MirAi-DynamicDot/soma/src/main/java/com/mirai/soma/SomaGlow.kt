package com.mirai.soma

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.RoundedCorner
import android.view.View
import android.widget.FrameLayout
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Lueur d'apparition de Sōma (maquette n° 1) :
 *  0 → 0,65 s : une tache lilas sort du bord droit, à hauteur du bouton latéral, et envahit l'écran ;
 *  0,55 → 1,1 s : ce voile se dissipe et se resserre en un anneau pastel sur les bords ;
 *  ensuite : l'anneau (pêche, rose, lilas, bleu) glisse lentement le long des bords.
 */
class SomaGlow(c: Context) : FrameLayout(c) {
    /** Hauteur du bouton latéral, en fraction de l'écran (Galaxy A52 : bord droit, vers 42 %). */
    var buttonY = 0.42f

    private val wash = Wash(c)
    private val ring = Ring(c)
    private var start = 0L
    private var leaving = -1L
    private var onGone: (() -> Unit)? = null
    var eco = false

    init {
        addView(wash, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(ring, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        isClickable = false
    }

    fun play() {
        start = System.nanoTime()
        leaving = -1
        if (!eco) {
            wash.setRenderEffect(RenderEffect.createBlurEffect(Theme.dp(context, 36f), Theme.dp(context, 36f), Shader.TileMode.DECAL))
            ring.setRenderEffect(RenderEffect.createBlurEffect(Theme.dp(context, 12f), Theme.dp(context, 12f), Shader.TileMode.DECAL))
        }
        tick()
    }

    /** Disparition (0,3 s), puis « done ». */
    fun leave(done: () -> Unit) {
        leaving = System.nanoTime()
        onGone = done
    }

    private fun tick() {
        val now = System.nanoTime()
        val t = (now - start) / 1e9f
        var fade = 1f
        if (leaving > 0) {
            fade = 1f - min(1f, (now - leaving) / 0.3e9f)
            if (fade <= 0f) { onGone?.invoke(); onGone = null; return }
        }
        wash.update(t, buttonY, fade)
        ring.update(t, fade)
        postOnAnimation { tick() }
    }

    private fun ease(x: Float) = 1f - (1f - x.coerceIn(0f, 1f)).let { it * it * it }
    private fun smooth(a: Float, b: Float, x: Float) = ((x - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    /** Le voile lilas qui sort du bouton. */
    private inner class Wash(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var r = 0f
        private var a = 0f
        private var y = 0.42f

        fun update(t: Float, buttonY: Float, fade: Float) {
            y = buttonY
            // Départ en petite tache au bord, puis croissance rapide (comme la maquette)
            val g = smooth(0f, 0.7f, t)
            r = Theme.dp(context, 90f) + hypot(width.toFloat(), height.toFloat()) * 1.2f * g * g
            a = smooth(0f, 0.18f, t) * (1f - smooth(0.6f, 1.0f, t)) * fade
            if (eco) a *= 0.6f
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            if (a <= 0.01f || r < 1f) return
            val cx = width * 1.02f
            val cy = height * y
            fun col(color: Int, alpha: Float) = Color.argb((alpha * a * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
            p.shader = RadialGradient(cx, cy, r,
                intArrayOf(col(0xD49CF7, 0.85f), col(0xE6A9EE, 0.6f), col(0xC6B2F4, 0.3f), col(0xFFFFFF, 0f)),
                floatArrayOf(0f, 0.4f, 0.72f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r, p)
        }
    }

    /** L'anneau pastel sur les bords de l'écran. */
    private inner class Ring(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val rect = RectF()
        private val m = Matrix()
        private var angle = 0f
        private var a = 0f
        private var t = 0f
        private var corner = -1f

        fun update(time: Float, fade: Float) {
            t = time
            a = smooth(0.55f, 1.1f, time) * fade
            angle = time * 26f                         // un tour en ~14 s
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            if (a <= 0.01f) return
            if (corner < 0) {
                corner = rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat()
                    ?: Theme.dp(context, 36f)
                if (corner <= 0f) corner = Theme.dp(context, 36f)
            }
            val w = width.toFloat(); val h = height.toFloat()
            val breathe = 1f + 0.08f * kotlin.math.sin(t * 1.6f)
            val stroke = Theme.dp(context, 30f) * breathe
            p.strokeWidth = stroke
            fun col(color: Int, alpha: Float = 1f) = Color.argb((alpha * a * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
            val sweep = SweepGradient(w / 2, h / 2,
                intArrayOf(col(0xF4A6E6), col(0xFFD3A3), col(0xFFC8A6), col(0xA2D4FF), col(0x9CC9FF), col(0xC6A6FA), col(0xF4A6E6)),
                floatArrayOf(0f, 0.16f, 0.3f, 0.48f, 0.62f, 0.8f, 1f))
            m.setRotate(angle, w / 2, h / 2)
            sweep.setLocalMatrix(m)
            p.shader = sweep
            // Halo intérieur diffus (large, léger)
            rect.set(0f, 0f, w, h)
            p.alpha = (0.38f * a * 255).toInt()
            p.strokeWidth = stroke * 3.2f
            c.drawRoundRect(rect, corner, corner, p)
            p.alpha = 255
            // Le trait est centré sur le bord : sa moitié intérieure fait la lueur.
            p.strokeWidth = stroke
            c.drawRoundRect(rect, corner, corner, p)
            // Liseré net, plus fin, pour un bord lumineux bien dessiné
            p.strokeWidth = max(2f, stroke * 0.22f)
            c.drawRoundRect(rect.apply { inset(p.strokeWidth / 2, p.strokeWidth / 2) }, corner, corner, p)
        }
    }
}
