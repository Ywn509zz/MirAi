package com.mirai.dynamicdot.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * Fond flouté des volets LineageOS (à la place du voile noir/blanc). Capture minuscule de ce qu'il y a
 * sous le volet, floutée une fois par capture (Frost), puis simplement étirée : rien de lourd par image.
 */
object ScrimBlur {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var view = WeakReference<View>(null)
    @Volatile private var bitmap: Bitmap? = null
    private val shot = Rect()
    private var lastDraw = 0L
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(1.3f) })
    }
    private val dim = Paint().apply { color = 0x38000000 }
    private val loc = IntArray(2)
    private val dst = RectF()

    private val grabber = BackdropGrabber(scale = 0.08f, frameMs = 70L) { bmp, r ->
        worker.execute {
            val soft = try { com.mirai.dynamicdot.panels.Frost.blur(bmp, 4, 3) } catch (t: Throwable) { null }
            main.post { if (soft != null) { bitmap = soft; shot.set(r); view.get()?.invalidate() } }
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (SystemClock.uptimeMillis() - lastDraw > 600 || view.get()?.isShown != true) {
                grabber.stop(); grabber.forgetSurface(); bitmap = null
            } else main.postDelayed(this, 400)
        }
    }

    private var lastAlpha = -1f
    private var lastMove = 0L
    /** Le volet bouge (s'ouvre, se ferme, suit le doigt) : le verre se contente alors d'un rendu léger. */
    fun moving() = SystemClock.uptimeMillis() - lastMove < 250
    private val settle = Runnable { SystemGlass.refreshLight() }

    /** Fond déjà flouté (et sa zone à l'écran) si le volet est ouvert : le verre des cartes s'en sert. */
    fun current(): Pair<Bitmap, Rect>? {
        val b = bitmap ?: return null
        if (SystemClock.uptimeMillis() - lastDraw > 500) return null
        return b to shot
    }

    fun draw(c: Canvas, v: View, alpha: Float) {
        if (alpha <= 0.01f || v.width == 0 || Dbg.on("debug.mirai.noscrim")) return
        lastDraw = SystemClock.uptimeMillis()
        if (kotlin.math.abs(alpha - lastAlpha) > 0.002f) { lastAlpha = alpha; lastMove = lastDraw; main.removeCallbacks(settle); main.postDelayed(settle, 260) }
        if (view.get() !== v) view = WeakReference(v)
        val root = v.rootView
        root.getLocationOnScreen(loc)
        val screen = Rect(loc[0], loc[1], loc[0] + root.width, loc[1] + root.height)
        grabber.start(root, screen)
        main.removeCallbacks(watchdog); main.postDelayed(watchdog, 400)
        val bmp = bitmap ?: return
        v.getLocationOnScreen(loc)
        dst.set((shot.left - loc[0]).toFloat(), (shot.top - loc[1]).toFloat(), (shot.right - loc[0]).toFloat(), (shot.bottom - loc[1]).toFloat())
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        paint.alpha = a
        c.drawBitmap(bmp, null, dst, paint)
        dim.alpha = (0x38 * alpha).toInt()
        c.drawRect(0f, 0f, v.width.toFloat(), v.height.toFloat(), dim)
    }
}
