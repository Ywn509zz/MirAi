package com.mirai.dynamicdot.glass

import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.SurfaceControl
import android.view.View
import com.mirai.dynamicdot.dot.log
import com.mirai.dynamicdot.dot.dlog
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/**
 * Capture la zone de l'écran située sous le Dot, sans le Dot lui-même.
 *
 * Tourne dans SystemUI, qui a le droit de lire l'écran (c'est lui qui fait les
 * captures d'écran). Passe par IWindowManager.captureDisplay, API cachée présente
 * sur Android 14 et 15 : si elle manque ou échoue, [supported] passe à false et le
 * Dot retombe sur un verre sans réfraction.
 */
class BackdropGrabber(
    /** Image capturée à cette fraction de la résolution : le flou masque la perte. */
    private val scale: Float = 0.5f,
    private val frameMs: Long = 50L, // 20 images/s
    private val onFrame: (Bitmap, Rect) -> Unit,
) {

    private val thread = HandlerThread("MiraiGlassBackdrop").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    @Volatile var supported = true
        private set
    private var failures = 0

    @Volatile private var running = false
    @Volatile private var released = false
    @Volatile private var region = Rect()
    @Volatile private var exclude: SurfaceControl? = null

    private val wms: Any? by lazy {
        try {
            XposedHelpers.callStaticMethod(Class.forName("android.view.WindowManagerGlobal"), "getWindowManagerService")
        } catch (t: Throwable) { fail("WindowManagerService", t); null }
    }

    /**
     * Vue dont la fenêtre est exclue de la capture. Référence faible : SystemGlass range les captures dans une
     * WeakHashMap indexée par la racine de la fenêtre ; une référence forte ici la retenait pour toujours.
     */
    @Volatile private var view: WeakReference<View>? = null

    /** Démarre (ou met à jour) la capture de [screenRect], en excluant la fenêtre de [view]. */
    fun start(view: View, screenRect: Rect) {
        if (!supported || released) return
        if (this.view?.get() !== view) this.view = WeakReference(view)
        // copie seulement si la zone change (appelé à chaque image) ; le fil de travail garde sa propre copie
        if (region != screenRect) region = Rect(screenRect)
        if (exclude == null) exclude = surfaceOf(view)
        if (running) return
        running = true
        worker.post(loop)
    }

    fun stop() {
        running = false
        worker.removeCallbacks(loop)
    }

    /** La fenêtre a pu être recréée : on reprendra sa surface au prochain start. */
    fun forgetSurface() { exclude = null }

    private var frames = 0L; private var spent = 0L; private var lastLog = 0L
    private var frameErrorLogged = false

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            val r = region
            val t0 = android.os.SystemClock.uptimeMillis()
            val bmp = if (r.width() > 0 && r.height() > 0) capture(r) else null
            if (bmp != null) {
                main.post {
                    if (!running) return@post
                    // exécuté hors de toute accroche : une exception ici ferait tomber SystemUI
                    try { onFrame(bmp, r) } catch (t: Throwable) {
                        if (!frameErrorLogged) { frameErrorLogged = true; log("verre liquide : image ignorée ($t)") }
                    }
                }
                frames++; spent += android.os.SystemClock.uptimeMillis() - t0
                if (t0 - lastLog > 3000) {
                    dlog("verre en direct : ${frames * 1000 / maxOf(1, t0 - lastLog + 1)} captures/s, ${spent / maxOf(1, frames)} ms chacune (${r.width()}x${r.height()} à ${scale})")
                    lastLog = t0; frames = 0; spent = 0
                }
            }
            // cadence fixe : on retire le temps déjà passé à capturer
            val spentNow = android.os.SystemClock.uptimeMillis() - t0
            if (running && supported) worker.postDelayed(this, (frameMs - spentNow).coerceAtLeast(2L))
        }
    }

    /** Une seule capture (hors de la fenêtre de [view]), sur le fil de travail ; résultat sur le fil principal. */
    fun captureOnce(view: View, r: Rect, done: (Bitmap?) -> Unit) {
        if (this.view?.get() !== view) this.view = WeakReference(view)
        if (exclude == null) exclude = surfaceOf(view)
        worker.post {
            // copie logicielle faite ici, pas sur le fil principal (la relecture GPU y faisait sauter des images)
            val b = try { capture(r)?.let { hw -> hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() } } } catch (t: Throwable) { null }
            main.post { try { done(b) } catch (t: Throwable) { log("verre liquide : capture unique ignorée ($t)") } }
        }
    }

    /**
     * Méthode de l'API cachée, résolue au premier appel puis gardée (avant : recherche par nom à chaque image).
     * Même résolution que XposedHelpers.callMethod. Utilisée seulement sur le fil de travail.
     */
    private class Call(private val name: String) {
        private var cls: Class<*>? = null
        private var m: Method? = null
        fun on(obj: Any, vararg args: Any?): Any? = method(obj.javaClass, args).invoke(obj, *args)
        fun static(c: Class<*>, vararg args: Any?): Any? = method(c, args).invoke(null, *args)
        private fun method(c: Class<*>, args: Array<out Any?>): Method {
            m?.let { if (cls === c) return it }
            return XposedHelpers.findMethodBestMatch(c, name, *args).also { m = it; cls = c }
        }
    }

    private var builderCtor: Constructor<*>? = null
    private var screenCaptureCls: Class<*>? = null
    private val setSourceCrop = Call("setSourceCrop")
    private val setFrameScale = Call("setFrameScale")
    private val setExcludeLayers = Call("setExcludeLayers")
    private val build = Call("build")
    private val createSyncCaptureListener = Call("createSyncCaptureListener")
    private val captureDisplay = Call("captureDisplay")
    private val getBuffer = Call("getBuffer")
    private val asBitmap = Call("asBitmap")
    private val getHardwareBuffer = Call("getHardwareBuffer")

    private fun capture(r: Rect): Bitmap? {
        val wm = wms ?: return null
        // Fenêtre détachée un instant (recréée, refermée…) : erreur passagère comptée comme les autres,
        // et non plus abandon définitif dès le premier essai
        val sc = exclude ?: view?.get()?.let { surfaceOf(it, fatal = false) }?.also { exclude = it }
            ?: return null.also { if (++failures >= 8) fail("surface introuvable", null) }
        return try {
            val ctor = builderCtor ?: Class.forName("android.window.ScreenCapture\$CaptureArgs\$Builder")
                .getConstructor().also { builderCtor = it }
            val builder = ctor.newInstance()
            setSourceCrop.on(builder, r)
            setFrameScale.on(builder, scale)
            setExcludeLayers.on(builder, arrayOf(sc))
            val args = build.on(builder)

            val screenCapture = screenCaptureCls ?: Class.forName("android.window.ScreenCapture").also { screenCaptureCls = it }
            val listener = createSyncCaptureListener.static(screenCapture)!!
            captureDisplay.on(wm, 0, args, listener)
            val shot = getBuffer.on(listener) ?: return null
            val bmp = asBitmap.on(shot) as? Bitmap
            failures = 0
            // Le bitmap garde sa propre référence au tampon : on libère la nôtre tout de suite
            (getHardwareBuffer.on(shot) as? HardwareBuffer)?.close()
            bmp
        } catch (t: Throwable) {
            // Erreur passagère (la fenêtre vient d'être recréée, la surface est libérée…) :
            // on oublie la surface, elle sera relue, et on n'abandonne qu'après plusieurs échecs
            exclude = null
            if (++failures >= 8) fail("capture", t)
            null
        }
    }

    /** [fatal] : un échec coupe la capture pour de bon (appel depuis start, la vue est affichée). */
    private fun surfaceOf(view: View, fatal: Boolean = true): SurfaceControl? = try {
        val vri = XposedHelpers.callMethod(view, "getViewRootImpl")
        XposedHelpers.callMethod(vri, "getSurfaceControl") as? SurfaceControl
    } catch (t: Throwable) {
        if (fatal) fail("surface du Dot", t)
        null
    }

    private fun fail(what: String, t: Throwable?) {
        if (!supported) return
        supported = false
        running = false
        log("verre liquide : $what impossible, repli sans réfraction (${t ?: ""})")
    }

    /** Arrête la capture et le fil de travail : à appeler quand on n'en a plus besoin (le fil ne s'arrête pas seul). */
    fun release() {
        released = true
        stop()
        thread.quitSafely()
    }
}
