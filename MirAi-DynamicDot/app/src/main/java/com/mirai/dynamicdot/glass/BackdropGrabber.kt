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
    @Volatile private var region = Rect()
    @Volatile private var exclude: SurfaceControl? = null

    private val wms: Any? by lazy {
        try {
            XposedHelpers.callStaticMethod(Class.forName("android.view.WindowManagerGlobal"), "getWindowManagerService")
        } catch (t: Throwable) { fail("WindowManagerService", t); null }
    }

    /** Démarre (ou met à jour) la capture de [screenRect], en excluant la fenêtre de [view]. */
    private var view: View? = null

    fun start(view: View, screenRect: Rect) {
        if (!supported) return
        this.view = view
        region = Rect(screenRect)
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

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            val r = region
            val t0 = android.os.SystemClock.uptimeMillis()
            val bmp = if (r.width() > 0 && r.height() > 0) capture(r) else null
            if (bmp != null) {
                main.post { if (running) onFrame(bmp, r) }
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
        this.view = view
        if (exclude == null) exclude = surfaceOf(view)
        worker.post {
            // copie logicielle faite ici, pas sur le fil principal (la relecture GPU y faisait sauter des images)
            val b = try { capture(r)?.let { hw -> hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() } } } catch (t: Throwable) { null }
            main.post { done(b) }
        }
    }

    private fun capture(r: Rect): Bitmap? {
        val wm = wms ?: return null
        val sc = exclude ?: view?.let { surfaceOf(it) }?.also { exclude = it }
            ?: return null.also { if (++failures >= 8) fail("surface introuvable", null) }
        return try {
            val builder = Class.forName("android.window.ScreenCapture\$CaptureArgs\$Builder")
                .getConstructor().newInstance()
            XposedHelpers.callMethod(builder, "setSourceCrop", r)
            XposedHelpers.callMethod(builder, "setFrameScale", scale)
            XposedHelpers.callMethod(builder, "setExcludeLayers", arrayOf(sc))
            val args = XposedHelpers.callMethod(builder, "build")

            val screenCapture = Class.forName("android.window.ScreenCapture")
            val listener = XposedHelpers.callStaticMethod(screenCapture, "createSyncCaptureListener")
            XposedHelpers.callMethod(wm, "captureDisplay", 0, args, listener)
            val shot = XposedHelpers.callMethod(listener, "getBuffer") ?: return null
            val bmp = XposedHelpers.callMethod(shot, "asBitmap") as? Bitmap
            failures = 0
            // Le bitmap garde sa propre référence au tampon : on libère la nôtre tout de suite
            (XposedHelpers.callMethod(shot, "getHardwareBuffer") as? HardwareBuffer)?.close()
            bmp
        } catch (t: Throwable) {
            // Erreur passagère (la fenêtre vient d'être recréée, la surface est libérée…) :
            // on oublie la surface, elle sera relue, et on n'abandonne qu'après plusieurs échecs
            exclude = null
            if (++failures >= 8) fail("capture", t)
            null
        }
    }

    private fun surfaceOf(view: View): SurfaceControl? = try {
        val vri = XposedHelpers.callMethod(view, "getViewRootImpl")
        XposedHelpers.callMethod(vri, "getSurfaceControl") as? SurfaceControl
    } catch (t: Throwable) {
        fail("surface du Dot", t)
        null
    }

    private fun fail(what: String, t: Throwable?) {
        if (!supported) return
        supported = false
        running = false
        log("verre liquide : $what impossible, repli sans réfraction (${t ?: ""})")
    }

    fun release() {
        stop()
        thread.quitSafely()
    }
}
