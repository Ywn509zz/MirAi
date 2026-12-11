package com.mirai.soma

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.RoundedCorner
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Nombre de tranches du contour lumineux. */
private const val SLICES = 72

/**
 * Lueur d'apparition de Sōma, dans l'esprit de celle de Gemini :
 *  0 → 0,6 s : la lueur naît au bouton latéral et s'étend des deux côtés jusqu'à couvrir tout le bord ;
 *  ensuite : elle reste sur tout le contour mais bouge sans cesse (vagues d'épaisseur et d'éclat qui tournent,
 *            couleurs bleu, violet, rose, pêche qui défilent), et une lueur basse éclaire la zone « Demander à Sōma ».
 * En haut, au centre, la lueur s'efface presque en passant derrière le Dynamic Dot.
 */
class SomaGlow(c: Context) : FrameLayout(c) {
    /** Hauteur du bouton latéral, en fraction de l'écran (Galaxy S22 / A52 : bord droit, vers 42 %). */
    var buttonY = 0.42f
    var eco = false

    private val bloom = Edge(c)
    private val low = Low(c)
    private var start = 0L
    private var leaving = -1L
    private var onGone: (() -> Unit)? = null
    /** Une seule boucle d'animation à la fois, arrêtée quand le panneau est caché. */
    private var ticking = false
    private val frame = Runnable { tick() }

    init {
        addView(low, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(bloom, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        isClickable = false
    }

    fun play() {
        start = System.nanoTime()
        leaving = -1
        if (!eco) {
            bloom.setRenderEffect(RenderEffect.createBlurEffect(dp(16f), dp(16f), Shader.TileMode.DECAL))
            low.setRenderEffect(RenderEffect.createBlurEffect(dp(30f), dp(30f), Shader.TileMode.DECAL))
        }
        if (!ticking) { ticking = true; tick() }
    }

    /** Disparition (0,3 s), puis « done ». */
    fun leave(done: () -> Unit) {
        if (!ticking) { done(); return }
        leaving = System.nanoTime()
        onGone = done
    }

    /** Arrête la boucle sans rien appeler (panneau déjà caché). */
    fun stop() {
        ticking = false
        onGone = null
        removeCallbacks(frame)
    }

    private fun tick() {
        if (!ticking) return
        val now = System.nanoTime()
        val t = (now - start) / 1e9f
        var fade = 1f
        if (leaving > 0) {
            fade = 1f - min(1f, (now - leaving) / 0.3e9f)
            if (fade <= 0f) { ticking = false; onGone?.invoke(); onGone = null; return }
        }
        bloom.update(t, fade); low.update(t, fade)
        postOnAnimation(frame)
    }

    private fun dp(v: Float) = Theme.dp(context, v)
    private fun smooth(a: Float, b: Float, x: Float) = ((x - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
    private fun easeOut(x: Float) = 1f - (1f - x.coerceIn(0f, 1f)).let { it * it * it }

    /** Couleurs de la lueur (dans l'ordre du tour). */
    private val palette = intArrayOf(0x5B8CFF, 0x8E6BFF, 0xD46BFF, 0xFF7AB6, 0xFFB38A, 0x7FB2FF, 0x5B8CFF)
    private fun argb(rgb: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(rgb), Color.green(rgb), Color.blue(rgb))

    /**
     * Lueur sur tout le bord : elle naît au bouton et s'étend des deux côtés, puis son épaisseur, son éclat
     * et ses couleurs ondulent et voyagent en continu le long du contour. Pas de trait net.
     */
    private inner class Edge(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val mask = Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.DST_OUT }
        private val m = Matrix()
        private val outline = Path()
        private var measure: PathMeasure? = null
        private var length = 0f
        private var origin = 0f
        private var t = 0f
        private var a = 0f
        // Ne dépendent que de la taille : créés dans onSizeChanged, pas à chaque image
        private var sweep: SweepGradient? = null
        private val slices = Array(SLICES) { Path() }

        fun update(time: Float, fade: Float) {
            t = time
            a = smooth(0f, 0.1f, time) * fade * (if (eco) 0.7f else 1f)
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            var corner = rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: 0f
            if (corner <= 0f) corner = dp(36f)
            outline.reset()
            outline.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), corner, corner, Path.Direction.CW)
            measure = PathMeasure(outline, true).also { pm ->
                length = pm.length
                val pos = FloatArray(2); var best = Float.MAX_VALUE
                var s = 0f
                while (s < length) {
                    pm.getPosTan(s, pos, null)
                    val d = (pos[0] - w).let { it * it } + (pos[1] - h * buttonY).let { it * it }
                    if (d < best) { best = d; origin = s }
                    s += 4f
                }
                // les tranches du contour (positions fixes une fois la taille connue)
                val step = length / SLICES
                for (k in 0 until SLICES) piece(pm, k * step, k * step + step + 1.5f, slices[k])
            }
            sweep = SweepGradient(w / 2f, h / 2f, IntArray(palette.size) { argb(palette[it], 1f) }, null)
            // masque du haut (là où est le Dot) : mêmes valeurs qu'avant, seule la largeur compte
            val cx = w / 2f; val keep = dp(80f); val soft = dp(60f)
            mask.shader = LinearGradient(cx - keep - soft, 0f, cx + keep + soft, 0f,
                intArrayOf(0x00000000, 0xCC000000.toInt(), 0xCC000000.toInt(), 0x00000000),
                floatArrayOf(0f, soft / (2 * (keep + soft)), 1f - soft / (2 * (keep + soft)), 1f), Shader.TileMode.CLAMP)
        }

        /** Morceau du contour [from, to] (positions sur le tour, éventuellement hors de [0, L]), écrit dans [seg]. */
        private fun piece(pm: PathMeasure, from: Float, to: Float, seg: Path) {
            seg.reset()
            var a0 = ((from % length) + length) % length
            var len = to - from
            while (len > 0f) {
                val take = min(len, length - a0)
                pm.getSegment(a0, a0 + take, seg, true)
                len -= take; a0 = 0f
            }
        }

        override fun onDraw(c: Canvas) {
            if (measure == null) return
            val sweep = sweep ?: return
            if (a <= 0.01f) return
            val w = width.toFloat(); val h = height.toFloat()
            m.setRotate(t * 34f, w / 2, h / 2)
            sweep.setLocalMatrix(m)
            p.shader = sweep

            val save = c.saveLayer(null, null)
            // Apparition : la lueur s'étend depuis le bouton, des deux côtés, jusqu'à couvrir tout le bord (0,6 s)
            val reach = easeOut(t / 0.6f) * length / 2f
            // Tout le contour, découpé en tranches : l'épaisseur et l'éclat ondulent et voyagent le long du bord
            // (deux vagues qui tournent en sens opposés), les couleurs tournent aussi.
            val step = length / SLICES
            for (k in 0 until SLICES) {
                val s0 = k * step; val mid = s0 + step / 2f
                // distance (le long du bord) au bouton, pour l'apparition
                val d = abs(((mid - origin) % length + length * 1.5f) % length - length / 2f)
                val front = ((reach - d) / dp(90f)).coerceIn(0f, 1f)
                if (front <= 0f) continue
                val u = mid / length * (2f * Math.PI.toFloat())
                val wave = 0.5f + 0.3f * sin(u * 3f - t * 1.9f) + 0.2f * sin(u * 5f + t * 1.3f + 1.7f)
                // à l'apparition, un surcroît d'éclat sur le front qui avance
                val flash = if (t < 0.9f) (1f - abs(reach - d) / dp(220f)).coerceIn(0f, 1f) * (1f - t / 0.9f) else 0f
                p.strokeWidth = dp(14f) + dp(30f) * wave + dp(24f) * flash
                p.alpha = (a * front * (0.55f + 0.45f * wave + 0.4f * flash).coerceAtMost(1f) * 255).toInt()
                c.drawPath(slices[k], p)
            }
            // Au centre du bord haut (là où est le Dot), la lueur s'amincit fortement (dégradé créé dans onSizeChanged)
            val cx = w / 2; val keep = dp(80f); val soft = dp(60f)
            c.drawRect(cx - keep - soft, 0f, cx + keep + soft, dp(80f), mask)
            c.restoreToCount(save)
        }
    }

    /** Lueur basse, très diffuse, derrière la zone de saisie. */
    private inner class Low(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var a = 0f
        private var t = 0f

        fun update(time: Float, fade: Float) {
            t = time
            a = smooth(0.25f, 0.9f, time) * fade * (if (eco) 0.5f else 1f)
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            if (a <= 0.01f) return
            val w = width.toFloat(); val h = height.toFloat()
            val drift = sin(t * 0.6f) * w * 0.08f
            fun blob(x: Float, y: Float, r: Float, rgb: Int, alpha: Float) {
                p.shader = RadialGradient(x, y, r, intArrayOf(argb(rgb, alpha * a), argb(rgb, 0f)), null, Shader.TileMode.CLAMP)
                c.drawCircle(x, y, r, p)
            }
            blob(w * 0.25f + drift, h * 1.02f, w * 0.75f, 0x5B8CFF, 0.45f)
            blob(w * 0.75f - drift, h * 1.03f, w * 0.70f, 0xB86BFF, 0.40f)
            blob(w * 0.5f, h * 1.05f, w * 0.55f, 0xFF7AB6, 0.22f)
        }
    }
}
