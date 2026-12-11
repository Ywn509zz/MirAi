package com.mirai.dynamicdot.panels

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.mirai.dynamicdot.glass.BackdropGrabber
import com.mirai.dynamicdot.glass.GlassRenderer
import com.mirai.dynamicdot.glass.SystemGlass

/** Capture de ce qu'il y a sous un panneau, partagée par le fond flouté et les boîtes de verre. */
class PanelBackdrop {
    var bitmap: Bitmap? = null; private set
    val rect = Rect()
    private val views = ArrayList<View>()
    /**
     * Vrai tant que le panneau s'ouvre, se ferme ou suit le doigt : les boîtes de verre se
     * contentent alors d'un voile uni (pas de lentille ni de flou), ce qui garde l'animation
     * fluide même sur un petit GPU. La lentille revient quand le panneau est posé.
     */
    /** Le flou vient du système (en direct) : pas de capture, les boîtes sont du verre dépoli translucide. */
    var systemBlur = false
    var moving = false
        set(v) { if (field != v) { field = v; views.forEach { it.invalidate() } } }
    // Verre en direct : le fond est recapturé en continu (12 images/s), le panneau ne se fige jamais
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var alive = true
    private var lastGlass = 0L
    // Le flou est calculé une fois par capture, sur la capture déjà minuscule : dessiner n'est plus qu'une image lissée,
    // donc rien de lourd à chaque image du glissement.
    // Créée au premier start : avec le flou du système, aucune capture (ni fil de travail) n'est nécessaire.
    private val grabberLazy = lazy { BackdropGrabber(scale = 0.07f, frameMs = 0L) { bmp, r ->
        worker.execute {
            val soft = try { Frost.blur(bmp, 3, 2) } catch (t: Throwable) { null }
            // la capture matérielle n'a pas d'autre utilisateur : son tampon graphique est rendu tout de suite
            // (au lieu d'attendre le ramasse-miettes)
            bmp.recycle()
            main.post {
                if (alive && soft != null) {
                    bitmap = soft; rect.set(r)
                    // Le flou de fond suit l'écran à chaque capture ; le verre liquide des cartes (lourd) ne se redessine
                    // que deux fois par seconde.
                    val now = android.os.SystemClock.uptimeMillis()
                    val all = now - lastGlass > 500
                    if (all) lastGlass = now
                    views.forEach { if (all || it is BackdropView) it.invalidate() }
                }
            }
        }
    } }
    private val grabber by grabberLazy

    /** Vue à invalider à chaque capture. Rien après stop() (le fond ne sert plus). */
    fun attach(v: View) { if (alive && v !in views) views += v }
    /** Vue retirée de l'écran (carte remplacée par un rebuild…) : plus rien à invalider, et elle n'est plus retenue. */
    fun detach(v: View) { views.remove(v) }
    // alive : un start posté (post) peut arriver après stop() ; il relançait alors une capture sans fin
    fun start(root: View, screen: Rect) { if (!systemBlur && alive) grabber.start(root, screen) }
    /** Fin du fond : après stop() il ne redémarre jamais, on rend donc la capture, son fil et celui du flou. */
    fun stop() {
        alive = false
        if (grabberLazy.isInitialized()) { grabber.stop(); grabber.forgetSurface(); grabber.release() }
        bitmap = null; views.clear()
        worker.shutdown()
    }
}

/** Fond plein écran : la capture, très floutée et assombrie, comme sous les panneaux iOS. */
@SuppressLint("ViewConstructor")
class BackdropView(ctx: Context, private val backdrop: PanelBackdrop, private val dim: Int) : View(ctx) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(1.35f) })
    }
    private val dimPaint = Paint().apply { color = dim }
    private val dst = RectF()
    private val loc = IntArray(2)

    init {
        backdrop.attach(this)
    }

    override fun onDraw(c: Canvas) {
        val bmp = backdrop.bitmap
        if (bmp != null) {
            getLocationOnScreen(loc)
            val r = backdrop.rect
            dst.set((r.left - loc[0]).toFloat(), (r.top - loc[1]).toFloat(), (r.right - loc[0]).toFloat(), (r.bottom - loc[1]).toFloat())
            c.drawBitmap(bmp, null, dst, paint)
        }
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
    }
}

/**
 * Boîte en verre liquide : la lentille (shader MIT de Liquid-Glass-Android) sur la capture
 * du panneau, un voile, puis le contenu. [tint] : voile posé sur le verre (couleur active…).
 */
@SuppressLint("ViewConstructor")
open class GlassBox(ctx: Context, private val backdrop: PanelBackdrop, var radius: Float) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val renderer = GlassRenderer(d)
    private val rect = RectF()
    private val radii = FloatArray(4)
    private val loc = IntArray(2)
    private val clip = Path()
    private val src = Rect()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; color = 0x33FFFFFF }

    /** Voile posé sur le verre (ARGB). Par défaut un léger blanc, comme le verre « clair » d'iOS. */
    var tint: Int = 0x14FFFFFF
        set(v) { field = v; invalidate() }

    init {
        setWillNotDraw(false)
        backdrop.attach(this)
    }

    // Inscrite seulement tant qu'elle est à l'écran : les cartes retirées par un rebuild restaient dans la liste
    // du fond (retenues et invalidées à chaque capture) jusqu'à la fermeture du panneau.
    override fun onAttachedToWindow() { super.onAttachedToWindow(); backdrop.attach(this) }
    override fun onDetachedFromWindow() { backdrop.detach(this); super.onDetachedFromWindow() }

    override fun dispatchDraw(c: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = minOf(radius, rect.height() / 2f, rect.width() / 2f)
        radii.fill(r)
        val bmp = backdrop.bitmap
        var glass = false
        clip.reset(); clip.addRoundRect(rect, r, r, Path.Direction.CW)
        if (bmp != null && backdrop.moving) {
            // Pendant le mouvement : le fond en direct, sans lentille (gratuit pour le GPU), avec le même voile
            // que le verre posé — pas de saut visible quand la lentille revient.
            getLocationOnScreen(loc)
            val br = backdrop.rect
            val sx = bmp.width / br.width().toFloat(); val sy = bmp.height / br.height().toFloat()
            src.set(((loc[0] - br.left) * sx).toInt(), ((loc[1] - br.top) * sy).toInt(),
                ((loc[0] + width - br.left) * sx).toInt(), ((loc[1] + height - br.top) * sy).toInt())
            c.save(); c.clipPath(clip); c.drawBitmap(bmp, src, rect, bmpPaint); c.restore()
            glass = true
        } else if (bmp != null && c.isHardwareAccelerated && !renderer.broken) {
            getLocationOnScreen(loc)
            glass = renderer.draw(c, rect, rect, r, null, 0f, 0f, loc, bmp, backdrop.rect, SystemGlass.settings, radii)
        }
        tintPaint.color = if (glass) tint else if (backdrop.systemBlur) 0x2EFFFFFF else 0xB0282830.toInt()
        c.drawPath(clip, tintPaint)
        if (!glass) c.drawPath(clip, rimPaint)
        c.save(); c.clipPath(clip); super.dispatchDraw(c); c.restore()
    }
}

// ---------------------------------------------------------------- petites aides

fun View.dp(v: Float) = v * resources.displayMetrics.density
fun View.dpi(v: Float) = (v * resources.displayMetrics.density).toInt()

fun label(ctx: Context, s: CharSequence, size: Float, color: Int, weight: Int = 400, lines: Int = 1) = TextView(ctx).apply {
    text = s
    textSize = size
    setTextColor(color)
    includeFontPadding = false
    typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), weight, false)
    maxLines = lines
    ellipsize = TextUtils.TruncateAt.END
}

object Tone {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val SOFT = 0xCCFFFFFF.toInt()
    const val FAINT = 0x8CFFFFFF.toInt()
    const val BLUE = 0xFF3D7BFF.toInt()
    const val GREEN = 0xFF30D158.toInt()
    const val ORANGE = 0xFFFF9F0A.toInt()
    const val PURPLE = 0xFF8E6BFF.toInt()
}


/** Flou de boîte répété (≈ gaussien) sur une petite image : donne un flou doux, calculé une seule fois par capture. */
object Frost {
    fun blur(src: Bitmap, radius: Int, passes: Int): Bitmap {
        val soft = src.copy(Bitmap.Config.ARGB_8888, true)
        val w = soft.width; val h = soft.height
        val px = IntArray(w * h); soft.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(maxOf(w, h))
        repeat(passes) {
            for (y in 0 until h) { box(px, y * w, 1, w, radius, tmp) }
            for (x in 0 until w) { box(px, x, w, h, radius, tmp) }
        }
        soft.setPixels(px, 0, w, 0, 0, w, h)
        return soft
    }

    /** Moyenne glissante de rayon [r] sur [n] pixels pris tous les [step] à partir de [start] (bords répétés). */
    private fun box(px: IntArray, start: Int, step: Int, n: Int, r: Int, tmp: IntArray) {
        var sr = 0; var sg = 0; var sb = 0
        val win = 2 * r + 1
        for (i in -r..r) { val c = px[start + step * i.coerceIn(0, n - 1)]; sr += c shr 16 and 255; sg += c shr 8 and 255; sb += c and 255 }
        for (i in 0 until n) {
            tmp[i] = (0xFF shl 24) or ((sr / win) shl 16) or ((sg / win) shl 8) or (sb / win)
            val add = px[start + step * (i + r + 1).coerceAtMost(n - 1)]; val rem = px[start + step * (i - r).coerceAtLeast(0)]
            sr += (add shr 16 and 255) - (rem shr 16 and 255); sg += (add shr 8 and 255) - (rem shr 8 and 255); sb += (add and 255) - (rem and 255)
        }
        for (i in 0 until n) px[start + step * i] = tmp[i]
    }
}
