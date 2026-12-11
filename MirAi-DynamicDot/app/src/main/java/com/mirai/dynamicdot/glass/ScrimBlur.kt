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

/**
 * Fond flouté des volets (à la place du voile noir/blanc). Capture minuscule de ce qu'il y a sous le volet,
 * gardée sur le GPU (image matérielle, jamais relue par le processeur), étirée puis floutée par le GPU
 * (RenderEffect) : aucun aller-retour GPU → processeur → GPU à chaque image.
 */
object ScrimBlur {
    private val main = Handler(Looper.getMainLooper())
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
    private val screen = Rect()

    // 30 captures/s, livrées telles quelles (texture GPU) : le flou se fait au dessin, sur le GPU.
    // Créée au premier dessin du voile : One UI (flou natif) n'en a jamais besoin, et n'a donc pas de fil en trop.
    private val grabber by lazy {
        BackdropGrabber(scale = 0.08f, frameMs = 33L) { bmp, r ->
            bitmap = bmp; shot.set(r); view.get()?.invalidate()
            // shot vient de recevoir les mêmes valeurs que r : inutile d'allouer une copie à chaque capture
            SystemGlass.onScrim(bmp, shot)
        }
    }
    private val node = android.graphics.RenderNode("MiraiScrim")
    private var nodeBlur = -1f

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

    // Flou natif de One UI (image déjà floutée par le système) : aucune capture ni calcul de notre côté
    @Volatile private var native: Bitmap? = null
    private val nativeShot = Rect()
    private var nativeAt = 0L
    private var nativeLogged: String? = null

    /** Le fond vient du flou natif de One UI (déjà flouté par le système). */
    fun isNative(): Boolean = native?.let { !it.isRecycled && SystemClock.uptimeMillis() - nativeAt < 500 } == true

    fun adoptNative(v: View) {
        val d = v.background
        val bmp = (d as? android.graphics.drawable.BitmapDrawable)?.bitmap
            ?: (d as? android.graphics.drawable.LayerDrawable)?.let { l -> (0 until l.numberOfLayers).firstNotNullOfOrNull { (l.getDrawable(it) as? android.graphics.drawable.BitmapDrawable)?.bitmap } }
        val kind = d?.javaClass?.name ?: "aucun"
        if (nativeLogged != kind) { nativeLogged = kind; com.mirai.dynamicdot.dot.log("verre : fond du volet One UI = $kind (image ${bmp?.width}x${bmp?.height})") }
        if (bmp == null || bmp.isRecycled) return
        native = bmp
        v.getLocationOnScreen(loc)
        nativeShot.set(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        nativeAt = SystemClock.uptimeMillis()
        lastDraw = nativeAt
    }

    /** Fond déjà flouté (et sa zone à l'écran) si le volet est ouvert : le verre des cartes s'en sert. */
    fun current(): Pair<Bitmap, Rect>? {
        native?.let { n -> if (!n.isRecycled && SystemClock.uptimeMillis() - nativeAt < 500) return n to nativeShot }
        val b = bitmap ?: return null
        if (SystemClock.uptimeMillis() - lastDraw > 500) return null
        return b to shot
    }

    /**
     * Dessine le fond flouté à la place du voile. false : le voile d'origine doit se dessiner (rendu logiciel :
     * la capture est une image matérielle qu'il ne sait pas dessiner ; avant, l'exception produisait ce même repli).
     */
    fun draw(c: Canvas, v: View, alpha: Float): Boolean {
        if (alpha <= 0.01f || v.width == 0 || Dbg.on("debug.mirai.noscrim")) return true
        lastDraw = SystemClock.uptimeMillis()
        if (kotlin.math.abs(alpha - lastAlpha) > 0.002f) { lastAlpha = alpha; lastMove = lastDraw; main.removeCallbacks(settle); main.postDelayed(settle, 260) }
        if (view.get() !== v) view = WeakReference(v)
        val root = v.rootView
        root.getLocationOnScreen(loc)
        screen.set(loc[0], loc[1], loc[0] + root.width, loc[1] + root.height)
        grabber.start(root, screen)
        main.removeCallbacks(watchdog); main.postDelayed(watchdog, 400)
        val bmp = bitmap ?: return true
        v.getLocationOnScreen(loc)
        dst.set((shot.left - loc[0]).toFloat(), (shot.top - loc[1]).toFloat(), (shot.right - loc[0]).toFloat(), (shot.bottom - loc[1]).toFloat())
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        paint.alpha = a
        if (c.isHardwareAccelerated) {
            // flou GPU franc sur l'image étirée (comme l'ancien flou logiciel : ~12 pixels de la capture)
            val radius = (dst.width() / bmp.width * 6f).coerceIn(40f, 160f)
            if (radius != nodeBlur) { nodeBlur = radius; node.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP)) }
            node.setPosition(0, 0, v.width, v.height)
            val rc = node.beginRecording(v.width, v.height)
            try { rc.drawBitmap(bmp, null, dst, paint) } finally { node.endRecording() }
            c.drawRenderNode(node)
        } else return false
        dim.alpha = (0x38 * alpha).toInt()
        c.drawRect(0f, 0f, v.width.toFloat(), v.height.toFloat(), dim)
        return true
    }
}
