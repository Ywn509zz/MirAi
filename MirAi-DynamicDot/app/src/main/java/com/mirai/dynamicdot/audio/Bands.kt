package com.mirai.dynamicdot.audio

import kotlin.math.hypot
import kotlin.math.pow

/**
 * Transforme une FFT (format Visualizer : re/im sur 8 bits) en 4 bandes 0..1, graves → aigus,
 * comme les visualiseurs « live » (iOS, Boring Notch) : bandes en échelle logarithmique,
 * gain automatique par bande (chaque barre utilise toute sa hauteur), montée vive et descente douce.
 */
class Bands {
    private val edges = intArrayOf(1, 3, 8, 24, 80)
    private val peak = FloatArray(4) { 6f }
    private val out = FloatArray(4)

    /** @return les 4 bandes, et vrai si le son est audible (pas un silence). */
    fun compute(fft: ByteArray): Pair<FloatArray, Boolean> {
        val bins = fft.size / 2
        var loud = false
        for (b in 0 until 4) {
            val from = edges[b].coerceAtMost(bins - 1); val to = edges[b + 1].coerceAtMost(bins)
            var sum = 0f; var n = 0
            for (k in from until to) { sum += hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat()); n++ }
            val mag = if (n > 0) sum / n else 0f
            if (mag > 1.5f) loud = true
            // gain automatique : le pic récent de la bande sert de plafond, il redescend lentement
            peak[b] = maxOf(mag, peak[b] * 0.985f, 6f)
            out[b] = (mag / peak[b]).coerceIn(0f, 1f).pow(0.75f)
        }
        return out.copyOf() to loud
    }
}
