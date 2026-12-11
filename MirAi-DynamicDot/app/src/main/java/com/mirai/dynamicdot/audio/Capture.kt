package com.mirai.dynamicdot.audio

import android.media.audiofx.Visualizer

/**
 * Capture du son joué (sortie générale, session 0) pour l'égaliseur du Dot, partagée par SystemUI
 * (AudioLevels) et par le service de l'app (AudioLevelService). Rien n'est enregistré : seules les
 * 6 bandes calculées par [Bands] sortent d'ici.
 */
object Capture {
    /**
     * Ouvre et démarre la capture. [onLevels] reçoit les bandes et vrai si le son est audible, sur le fil
     * qui appelle cette fonction (le Visualizer y crée son Handler). Lève une exception si Android refuse :
     * rien ne reste alors ouvert.
     */
    fun open(bands: Bands, onLevels: (FloatArray, Boolean) -> Unit): Visualizer {
        val v = Visualizer(0)
        try {
            v.captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
            // « tel que joué » : le mode normalisé (par défaut) remet chaque capture au même niveau
            // et écrase les temps forts — les barres restaient figées
            try { v.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED } catch (_: Throwable) {}
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                // forme d'onde brute : la FFT est faite par Bands, en précision réelle
                override fun onWaveFormDataCapture(vz: Visualizer?, w: ByteArray?, rate: Int) {
                    val (b, loud) = bands.compute(w ?: return, rate)
                    onLevels(b, loud)
                }
                override fun onFftDataCapture(vz: Visualizer?, fft: ByteArray?, rate: Int) {}
            }, Visualizer.getMaxCaptureRate(), true, false)
            v.enabled = true
        } catch (t: Throwable) {
            close(v)
            throw t
        }
        return v
    }

    /** Arrête et libère la capture ; libère même si l'arrêt échoue. */
    fun close(v: Visualizer?) {
        if (v == null) return
        try { v.enabled = false } catch (_: Throwable) {}
        try { v.release() } catch (_: Throwable) {}
    }
}
