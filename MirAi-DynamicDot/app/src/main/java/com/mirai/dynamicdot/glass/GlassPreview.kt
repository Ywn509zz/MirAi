package com.mirai.dynamicdot.glass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import kotlin.math.cos
import kotlin.math.sin

/**
 * Aperçu du Liquid Drop dans les réglages : une goutte de verre posée sur un fond coloré qui bouge.
 * Elle applique chaque réglage tout de suite (même rendu que dans l'interface système)
 * et suit le doigt : on voit la lentille déformer ce qui passe dessous, en direct.
 */
class GlassPreview(ctx: Context) : View(ctx) {
    var settings = GlassSettings()
        set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val renderer = GlassRenderer(d)
    private val scale = 0.5f
    private var backdrop: Bitmap? = null
    private var bc: Canvas? = null
    private val bp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); typeface = Typeface.create("sans-serif-black", Typeface.NORMAL) }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pill = RectF()
    private val loc = IntArray(2)
    private val shot = Rect()
    private val start = SystemClock.uptimeMillis()
    private var dropX = 0.5f; private var dropY = 0.5f
    private var dragging = false

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 24 * d) }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w <= 0 || h <= 0) return
        backdrop = Bitmap.createBitmap((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bc = Canvas(backdrop!!)
    }

    /** Fond animé : grandes taches de couleur et texte qui défilent (pour bien voir la déformation). */
    private fun paintBackdrop(t: Float) {
        val c = bc ?: return
        val w = c.width.toFloat(); val h = c.height.toFloat()
        c.drawColor(0xFF0B0C1F.toInt())
        fun blob(x: Float, y: Float, r: Float, col: Int) {
            bp.shader = RadialGradient(x, y, r, intArrayOf(col, col and 0x00FFFFFF), null, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r, bp)
        }
        blob(w * (0.25f + 0.15f * sin(t * 0.7f)), h * (0.35f + 0.2f * cos(t * 0.5f)), w * 0.45f, 0xFF5B8CFF.toInt())
        blob(w * (0.75f + 0.12f * cos(t * 0.6f)), h * (0.6f + 0.2f * sin(t * 0.8f)), w * 0.42f, 0xFFD46BFF.toInt())
        blob(w * (0.5f + 0.25f * sin(t * 0.4f + 2f)), h * (0.85f + 0.1f * cos(t)), w * 0.35f, 0xFFFFB38A.toInt())
        // bandes et texte qui défilent
        bp.shader = LinearGradient(0f, 0f, w, 0f, 0x33FFFFFF, 0x00FFFFFF, Shader.TileMode.MIRROR)
        val off = (t * 18f) % (w / 3f)
        var x = -w / 3f + off
        while (x < w) { c.drawRect(x, 0f, x + w / 12f, h, bp); x += w / 6f }
        txt.textSize = h * 0.28f
        val word = "MirAi  Liquid Drop  "
        val tw = txt.measureText(word)
        var tx = -((t * 30f) % tw)
        while (tx < w) { c.drawText(word, tx, h * 0.62f, txt); tx += tw }
        backdrop?.let { it.prepareToDraw() }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = backdrop ?: return
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        paintBackdrop(t)
        canvas.drawBitmap(bmp, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), null)

        // La goutte : flotte doucement, ou suit le doigt
        val pw = width * 0.62f; val ph = 64 * d
        if (!dragging) { dropX = 0.5f + 0.06f * sin(t * 0.9f); dropY = 0.5f + 0.08f * cos(t * 0.7f) }
        val cx = (dropX * width).coerceIn(pw / 2, width - pw / 2); val cy = (dropY * height).coerceIn(ph / 2, height - ph / 2)
        pill.set(cx - pw / 2, cy - ph / 2, cx + pw / 2, cy + ph / 2)
        getLocationOnScreen(loc)
        shot.set(loc[0], loc[1], loc[0] + width, loc[1] + height)
        val s = settings
        if (s.enabled) {
            val r = ph / 2
            val ok = renderer.draw(canvas, pill, pill, r, null, 0f, 0f, loc, bmp, shot, s, floatArrayOf(r, r, r, r))
            if (ok) {
                // voile du verre (le réglage « transparence »)
                tint.color = Color.argb(((1f - s.transparency / 100f * 0.85f) * 120).toInt(), 30, 32, 52)
                canvas.drawRoundRect(pill, r, r, tint)
            }
        }
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dragging = true; parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; parent?.requestDisallowInterceptTouchEvent(false) }
        }
        dropX = (e.x / width).coerceIn(0f, 1f); dropY = (e.y / height).coerceIn(0f, 1f)
        return true
    }
}
