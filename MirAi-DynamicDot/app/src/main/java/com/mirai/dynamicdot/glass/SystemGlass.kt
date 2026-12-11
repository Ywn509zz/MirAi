package com.mirai.dynamicdot.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Verre liquide de l'interface système (volet, bannières, réglages rapides, volume,
 * menu marche/arrêt). Tourne dans SystemUI.
 *
 * Chaque fenêtre qui contient du verre capture l'écran situé sous elle (sans elle-même),
 * seulement tant qu'elle est affichée ; chaque élément en verre dessine la lentille dans
 * ses propres bords, puis son fond d'origine par-dessus, rendu semi-transparent : il
 * garde la couleur du thème, donc le texte reste lisible.
 */
object SystemGlass {

    enum class Zone { NOTIFICATIONS, QUICK_SETTINGS, VOLUME, POWER_MENU }

    @Volatile var settings = GlassSettings()
        private set
    private val main = Handler(Looper.getMainLooper())
    private val captures = WeakHashMap<View, WindowCapture>()
    private val renderers = WeakHashMap<Any, GlassRenderer>()
    private val loc = IntArray(2)

    fun update(s: GlassSettings) {
        settings = s
        main.post { captures.values.forEach { it.invalidateAll() } }
    }

    fun enabled(z: Zone): Boolean = settings.enabled && when (z) {
        Zone.NOTIFICATIONS -> settings.notifications
        Zone.QUICK_SETTINGS -> settings.quickSettings
        Zone.VOLUME -> settings.volume
        Zone.POWER_MENU -> settings.powerMenu
    }

    /** Opacité du fond d'origine posé sur le verre (le réglage « transparence »). */
    fun tintAlpha(zone: Zone? = null): Int {
        val base = ((1f - settings.transparency / 100f * 0.85f) * 255).toInt()
        // Le volume est un petit panneau étroit posé sur des widgets : à travers un verre clair, leur texte
        // ressort bavé et déformé. On le garde presque opaque.
        return if (zone == Zone.VOLUME) maxOf(base, (0.90f * 255).toInt()) else base
    }

    /**
     * Dessine le verre de [owner] dans [rect] (coordonnées de [view]).
     * @return false si le fond n'est pas encore capturé : l'appelant dessine alors normalement.
     */
    fun draw(canvas: Canvas, view: View, owner: Any, rect: RectF, radii: FloatArray): Boolean {
        if (Dbg.on("debug.mirai.noglass")) return false
        if (!canvas.isHardwareAccelerated || rect.width() < 4f || rect.height() < 4f) return false.also { if (Dbg.on(DBG_LOG)) stat("refus (rendu logiciel ou trop petit)") }
        val root = view.rootView ?: return false
        // Volet ouvert : on réutilise son fond déjà flouté, sans flou par carte (bien plus léger, surtout sur le S7)
        ScrimBlur.current()?.let { (bmp, shot) ->
            if (moved(view) || ScrimBlur.moving()) return drawLight(canvas, view, rect, radii, bmp, shot)
            val r = renderers.getOrPut(owner) { GlassRenderer(view.resources.displayMetrics.density) }
            if (r.broken) return false
            view.getLocationOnScreen(loc)
            scrimViews += view
            return r.draw(canvas, rect, rect, radii.max(), null, 0f, 0f, loc, bmp, shot, if (ScrimBlur.isNative()) unblurred() else frosted(), radii)
        }
        val cap = captures.getOrPut(root) { WindowCapture(root) }
        cap.request(view)
        // Statistiques visibles seulement dans le journal de mise au point : rien n'est calculé sinon
        val bmp = cap.bitmap ?: return false.also { if (Dbg.on(DBG_LOG)) stat("attente de capture") }
        if (Dbg.on(DBG_LOG)) stat("dessiné : ${view.javaClass.simpleName}")
        val r = renderers.getOrPut(owner) { GlassRenderer(view.resources.displayMetrics.density) }
        if (r.broken) return false
        view.getLocationOnScreen(loc)
        return r.draw(
            canvas, rect, rect, radii.max(), null, 0f, 0f,
            loc, bmp, cap.rect, frosted(), radii
        )
    }

    private val scrimViews = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val scrimLoc = IntArray(2)

    /** Nouveau fond du volet : les cartes en verre reçoivent la texture sans se redessiner. */
    fun onScrim(bmp: Bitmap, shot: Rect) {
        if (ScrimBlur.moving()) return
        var root: View? = null
        scrimViews.forEach { v ->
            if (!v.isShown) return@forEach
            v.getLocationOnScreen(scrimLoc)
            if (renderers[v]?.refresh(bmp, shot, scrimLoc) == true) root = v.rootView else v.invalidate()
        }
        root?.invalidate()
    }

    private const val DBG_LOG = "debug.mirai.log"
    private val stats = HashMap<String, Int>()
    private var lastStat = 0L
    /** Diagnostic : ce que le verre a fait, résumé toutes les 3 s dans le journal. */
    private fun stat(k: String) {
        stats[k] = (stats[k] ?: 0) + 1
        val now = SystemClock.uptimeMillis()
        if (now - lastStat > 3000) { lastStat = now; com.mirai.dynamicdot.dot.dlog("verre système : $stats"); stats.clear() }
    }

    private val lightViews = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val lightPath = android.graphics.Path()
    private val lightSrc = Rect()
    private val lightPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val rimPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }

    /**
     * Verre « léger » pendant que le volet bouge : le fond flouté découpé à la forme de la carte et un liseré
     * clair, sans lentille (le shader de la lentille, recalculé à chaque image sur chaque tuile, faisait
     * saccader le volet du S7). La lentille revient dès que le volet est posé.
     */
    private fun drawLight(c: Canvas, v: View, rect: RectF, radii: FloatArray, bmp: Bitmap, shot: Rect): Boolean {
        lightViews += v
        v.getLocationOnScreen(loc)
        val sx = bmp.width / shot.width().toFloat(); val sy = bmp.height / shot.height().toFloat()
        lightSrc.set(((loc[0] + rect.left - shot.left) * sx).toInt(), ((loc[1] + rect.top - shot.top) * sy).toInt(),
            ((loc[0] + rect.right - shot.left) * sx).toInt(), ((loc[1] + rect.bottom - shot.top) * sy).toInt())
        val r = radii.max()
        lightPath.reset(); lightPath.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
        c.save(); c.clipPath(lightPath); c.drawBitmap(bmp, lightSrc, rect, lightPaint); c.restore()
        rimPaint.strokeWidth = v.resources.displayMetrics.density
        rimPaint.color = 0x40FFFFFF
        c.drawPath(lightPath, rimPaint)
        return true
    }

    private val lastPos = WeakHashMap<View, Long>()
    private var lastMotion = 0L
    private val settleRun = Runnable { refreshLight() }

    /** La carte a bougé depuis sa dernière image (volet qui suit le doigt, défilement) ? */
    private fun moved(v: View): Boolean {
        v.getLocationOnScreen(loc)
        val key = (loc[0].toLong() shl 32) or (loc[1].toLong() and 0xffffffffL)
        val prev = lastPos.put(v, key)
        val now = SystemClock.uptimeMillis()
        if (prev != null && prev != key) {
            lastMotion = now
            main.removeCallbacks(settleRun); main.postDelayed(settleRun, 220)
        }
        return now - lastMotion < 200
    }

    /** Le volet vient de se poser : les cartes redessinent leur vraie lentille. */
    fun refreshLight() { lightViews.forEach { it.invalidate() }; lightViews.clear() }

    private var plainFrom: GlassSettings? = null
    private var plainCache = GlassSettings()
    private fun unblurred(): GlassSettings {
        val s = settings
        // fond du volet déjà flouté : seulement un complément, pour que le réglage « flou » se voie aussi ici
        // (capture minuscule non floutée : un minimum de flou GPU pour en cacher les pixels)
        if (s !== plainFrom) { plainFrom = s; plainCache = s.copy(blur = (s.blur * 0.6f).toInt().coerceAtLeast(6)) }
        return plainCache
    }

    private var frostedFrom: GlassSettings? = null
    private var frostedCache = GlassSettings()

    /**
     * Les volets et cartes sont posés sur un fond désormais visible (pas de voile) : le verre doit
     * flouter franchement ce qu'il y a derrière, comme le verre dépoli d'iOS, tout en gardant sa lentille.
     * Le réglage « flou » de l'app reste la référence (x2,5 ici).
     */
    private fun frosted(): GlassSettings {
        val s = settings
        if (s !== frostedFrom) { frostedFrom = s; frostedCache = s.copy(blur = (s.blur * 2.5f).toInt().coerceAtLeast(18)) }
        return frostedCache
    }

    /** Rayon des coins d'un fond, si on sait le lire. */
    fun radiusOf(d: Drawable?, fallback: Float): Float {
        when (d) {
            is GradientDrawable -> {
                d.cornerRadii?.let { return it.maxOrNull() ?: fallback }
                if (d.cornerRadius > 0f) return d.cornerRadius
            }
            is DrawableWrapper -> return radiusOf(d.drawable, fallback)
            is LayerDrawable -> for (i in 0 until d.numberOfLayers) {
                val r = radiusOf(d.getDrawable(i), -1f)
                if (r > 0f) return r
            }
        }
        return fallback
    }

    /** Marque posée sur une vue dont le fond doit devenir du verre. */
    /** [alpha] : opacité imposée au fond d'origine (-1 = réglage « transparence »). */
    class Mark(val zone: Zone, val radius: Float, val alpha: Int = -1)

    /** Clé de tag : octet haut 0x7E, distinct des identifiants de SystemUI (0x7F…). */
    const val TAG_KEY = 0x7E4D4952

    /**
     * Le fond de [v] devient du verre. On ne remplace pas le fond (du code système le relit
     * en supposant son type exact) : on marque la vue, et l'accroche sur View.drawBackground
     * dessine la lentille juste avant lui.
     */
    fun mark(v: View, zone: Zone, radius: Float, alpha: Int = -1) {
        if (v.getTag(TAG_KEY) == null) v.setTag(TAG_KEY, Mark(zone, radius, alpha))
    }

    private val bgRect = RectF()
    private val bgRadii = FloatArray(4)

    /** Appelé avant View.drawBackground : renvoie le niveau de calque à restaurer, ou -1. */
    fun beforeBackground(v: View, c: Canvas): Int {
        val m = v.getTag(TAG_KEY) as? Mark ?: return -1
        if (!enabled(m.zone)) return -1
        val bg = v.background ?: return -1
        val b = bg.bounds
        bgRect.set(b.left + v.scrollX.toFloat(), b.top + v.scrollY.toFloat(), b.right + v.scrollX.toFloat(), b.bottom + v.scrollY.toFloat())
        if (bgRect.isEmpty) bgRect.set(v.scrollX.toFloat(), v.scrollY.toFloat(), v.scrollX + v.width.toFloat(), v.scrollY + v.height.toFloat())
        bgRadii.fill(minOf(m.radius, bgRect.height() / 2f, bgRect.width() / 2f))
        val drawn = try { draw(c, v, v, bgRect, bgRadii) } catch (t: Throwable) { false }
        return if (drawn) c.saveLayerAlpha(bgRect, if (m.alpha >= 0) m.alpha else tintAlpha(m.zone)) else -1
    }

    /** Capture de l'écran sous une fenêtre, tant que du verre y est dessiné. */
    private class WindowCapture(root: View) {
        private val rootRef = WeakReference(root)
        @Volatile var bitmap: Bitmap? = null
        val rect = Rect()
        private val views = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
        private var lastRequest = 0L
        private var running = false
        private val loc = IntArray(2)
        private val screen = Rect()
        /**
         * Capture en cours (avec son fil de travail) : créée au premier dessin, rendue quand la capture s'arrête.
         * Avant, chaque fenêtre gardait un fil pour toujours (menu marche/arrêt : une fenêtre neuve à chaque ouverture).
         */
        private var grabber: BackdropGrabber? = null

        // 30 captures/s : le verre suit bien mieux ce qui bouge derrière ; image plus réduite, le flou la cache
        private fun newGrabber() = BackdropGrabber(scale = 0.25f, frameMs = 33L) { bmp, r ->
            bitmap = bmp
            rect.set(r)
            // Les verres déjà dessinés reçoivent juste la nouvelle texture ; seule la racine est invalidée
            // (les vues gardent leur dessin : pas de redessin du volet entier à chaque capture)
            var swapped = false
            views.forEach { v ->
                v.getLocationOnScreen(loc)
                if (renderers[v]?.refresh(bmp, r, loc) == true) swapped = true else v.invalidate()
            }
            if (swapped) rootRef.get()?.invalidate()
        }

        fun invalidateAll() = views.forEach { it.invalidate() }

        fun request(v: View) {
            views += v
            lastRequest = SystemClock.uptimeMillis()
            val root = rootRef.get() ?: return
            root.getLocationOnScreen(loc)
            screen.set(loc[0], loc[1], loc[0] + root.width, loc[1] + root.height)
            if (screen.isEmpty) return
            (grabber ?: newGrabber().also { grabber = it }).start(root, screen)
            if (!running) {
                running = true
                main.postDelayed(watchdog, 500)
            }
        }

        /** Fenêtre fermée ou plus rien à dessiner : on coupe la capture (et son fil). */
        private val watchdog = object : Runnable {
            override fun run() {
                val root = rootRef.get()
                val idle = SystemClock.uptimeMillis() - lastRequest > 700
                if (root == null || !root.isShown || idle) {
                    grabber?.let { it.stop(); it.forgetSurface(); it.release() }
                    grabber = null
                    bitmap = null
                    running = false
                } else main.postDelayed(this, 500)
            }
        }
    }
}


/**
 * Interrupteurs de test (setprop debug.mirai.xxx 1), relus au plus une fois par seconde.
 * Table sûre entre fils : certaines fenêtres de SystemUI (ScreenDecorOverlay…) ont leur propre fil d'interface.
 */
object Dbg {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()
    fun on(k: String): Boolean {
        val now = SystemClock.uptimeMillis()
        cache[k]?.let { if (now - it.first < 1000) return it.second }
        val v = try { de.robv.android.xposed.XposedHelpers.callStaticMethod(Class.forName("android.os.SystemProperties"), "getBoolean", k, false) as Boolean } catch (_: Throwable) { false }
        cache[k] = now to v
        return v
    }
}
