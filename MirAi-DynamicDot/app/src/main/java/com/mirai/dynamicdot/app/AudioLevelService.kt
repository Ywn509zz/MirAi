package com.mirai.dynamicdot.app

import android.app.Service
import android.content.Intent
import android.media.audiofx.Visualizer
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import com.mirai.dynamicdot.audio.Bands

/**
 * Niveau du son joué, pour l'égaliseur du Dot, quand SystemUI n'a pas le droit de le lire
 * (LineageOS : il lui manque MODIFY_AUDIO_SETTINGS). Rien n'est enregistré : seules 6 valeurs
 * de 0 à 1 partent, environ 20 fois par seconde, et uniquement vers SystemUI.
 */
class AudioLevelService : Service() {
    private var viz: Visualizer? = null
    private val clients = ArrayList<Messenger>()
    private val bands = Bands()

    private val inbox = Handler(Looper.getMainLooper()) { msg ->
        // SystemUI partage parfois son uid (android.uid.systemui) : on regarde les paquets de l'appelant
        val pkgs = packageManager.getPackagesForUid(msg.sendingUid).orEmpty()
        if (msg.what == REGISTER && msg.replyTo != null && ("com.android.systemui" in pkgs || msg.sendingUid == android.os.Process.myUid())) {
            clients += msg.replyTo
            start()
        }
        true
    }

    override fun onBind(intent: Intent?): IBinder = Messenger(inbox).binder

    override fun onUnbind(intent: Intent?): Boolean { stop(); clients.clear(); return false }

    override fun onDestroy() { stop(); super.onDestroy() }

    private fun start() {
        if (viz != null) return
        try {
            viz = Visualizer(0).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
            // « tel que joué » : le mode normalisé (par défaut) remet chaque capture au même niveau
            // et écrase les temps forts — les barres restaient figées
            try { scalingMode = Visualizer.SCALING_MODE_AS_PLAYED } catch (_: Throwable) {}
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, r: Int) {}
                    // forme d'onde brute : la FFT est faite par Bands, en précision réelle
                    override fun onWaveFormDataCapture(v: Visualizer?, w: ByteArray?, r: Int) {
                        val (b, loud) = bands.compute(w ?: return, r)
                        val it = clients.iterator()
                        while (it.hasNext()) {
                            val m = Message.obtain(null, LEVELS).apply { data = Bundle().apply { putFloatArray("b", b); putBoolean("loud", loud) } }
                            try { it.next().send(m) } catch (t: Throwable) { it.remove() }
                        }
                    }
                }, Visualizer.getMaxCaptureRate(), true, false)
                enabled = true
            }
        } catch (t: Throwable) { Log.w("MiraiDot", "service égaliseur : Visualizer refusé ($t)") }
    }

    private fun stop() {
        try { viz?.enabled = false; viz?.release() } catch (_: Throwable) {}
        viz = null
    }

    companion object {
        const val REGISTER = 1
        const val LEVELS = 2
    }
}
