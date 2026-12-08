package com.mirai.dynamicdot.dot

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.mirai.dynamicdot.audio.Bands

/**
 * Niveau du son joué par le téléphone, en 6 bandes (infrabasses → aigus), pour l'égaliseur du Dot.
 * D'abord Visualizer directement dans SystemUI (One UI le permet) ; sinon (LineageOS) via le
 * service de l'app MirAi, qui a les droits. Si rien ne marche, [bands] renvoie null et
 * l'égaliseur anime seul. Rien n'est enregistré.
 */
object AudioLevels {
    @Volatile var context: Context? = null
    private var viz: Visualizer? = null
    private var users = 0
    private var localFailed = false
    private val bandsCalc = Bands()
    @Volatile private var levels: FloatArray? = null
    @Volatile private var lastData = 0L
    @Volatile private var lastLoud = 0L
    private var lastDiag = 0L

    private val main = Handler(Looper.getMainLooper())
    private var conn: ServiceConnection? = null
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.what == 2) msg.data.getFloatArray("b")?.let { push(it, msg.data.getBoolean("loud")) }
        true
    })

    fun acquire() {
        users++
        if (users > 1) return
        if (!localFailed) try {
            val v = Visualizer(0)
            v.captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
            // « tel que joué » : le mode normalisé (par défaut) remet chaque capture au même niveau
            // et écrase les temps forts — les barres restaient figées
            try { v.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED } catch (_: Throwable) {}
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                // forme d'onde brute : la FFT est faite par Bands, en précision réelle
                override fun onWaveFormDataCapture(vz: Visualizer?, w: ByteArray?, rate: Int) {
                    val (b, loud) = bandsCalc.compute(w ?: return, rate); push(b, loud)
                }
                override fun onFftDataCapture(vz: Visualizer?, fft: ByteArray?, rate: Int) {}
            }, Visualizer.getMaxCaptureRate(), true, false)
            v.enabled = true
            viz = v
            log("égaliseur : son réel capté dans SystemUI")
            return
        } catch (t: Throwable) {
            localFailed = true
            log("égaliseur : SystemUI ne peut pas lire le son ($t), passage par l'app MirAi")
        }
        bindService()
    }

    fun release() {
        users = (users - 1).coerceAtLeast(0)
        if (users > 0) return
        try { viz?.enabled = false; viz?.release() } catch (_: Throwable) {}
        viz = null; levels = null
        conn?.let { c -> try { context?.unbindService(c) } catch (_: Throwable) {} }
        conn = null
    }

    private fun bindService() {
        val ctx = context ?: return
        val c = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
                try { Messenger(b).send(Message.obtain(null, 1).apply { replyTo = inbox }) } catch (t: Throwable) { log("égaliseur : service injoignable ($t)") }
                log("égaliseur : son réel capté via l'app MirAi")
            }
            override fun onServiceDisconnected(n: ComponentName?) {}
            // L'app MirAi a été mise à jour ou tuée : on se reconnecte
            override fun onBindingDied(n: ComponentName?) {
                try { ctx.unbindService(this) } catch (_: Throwable) {}
                conn = null
                if (users > 0) main.postDelayed({ if (users > 0 && conn == null) bindService() }, 1500)
            }
        }
        val ok = try {
            ctx.bindService(Intent().setClassName("com.mirai.dynamicdot", "com.mirai.dynamicdot.app.AudioLevelService"), c, Context.BIND_AUTO_CREATE)
        } catch (t: Throwable) { false }
        if (ok) conn = c else log("égaliseur : service MirAi indisponible, animation libre")
    }

    private fun push(b: FloatArray, loud: Boolean) {
        val now = android.os.SystemClock.uptimeMillis()
        lastData = now
        if (loud) lastLoud = now
        levels = b
        if (now - lastDiag > 5000) { lastDiag = now; dlog("égaliseur : bandes=${b.joinToString { "%.2f".format(it) }} audible=$loud") }
    }

    /** Bandes 0..1, ou null si rien de fiable (pas de capture, ou silence : son joué ailleurs, coupé…). */
    fun bands(): FloatArray? {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastData > 400 || now - lastLoud > 1200) return null
        return levels
    }
}
