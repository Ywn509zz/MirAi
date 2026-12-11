package com.mirai.dynamicdot.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/**
 * Transforme le son joué (forme d'onde du Visualizer, 8 bits) en 6 bandes 0..1, de gauche à droite :
 * infrabasses (~20–60 Hz), « boum » de la grosse caisse (60–120 Hz), bas-médiums (300–800 Hz),
 * médiums, voix (800 Hz–2,5 kHz), hauts-médiums (2,5–7 kHz), aigus (7–16 kHz : cymbales, charleston).
 *
 * Android ne donne que des tranches de ~21 ms (1024 échantillons) : on ne distingue pas mieux que ~47 Hz,
 * donc la barre des infrabasses est la toute première case de la FFT (le continu est retiré avant).
 *
 * La FFT est faite ici, en nombres à virgule avec une fenêtre de Hann : celle que fournit Android
 * est arrondie sur 8 bits et rend graves et aigus très bruités (barres qui sautent au hasard).
 *
 * Chaque barre montre la puissance réelle de sa bande, en décibels comme l'oreille, avec un seul gain
 * automatique pour toutes ; s'y ajoutent son mouvement dans la dernière seconde (entre son creux
 * et son pic récents) et l'attaque : les graves sautent sur chaque « boum », la droite sur chaque cymbale.
 */
class Bands {
    private val lo = floatArrayOf(20f, 60f, 300f, 800f, 2500f, 7000f)
    private val hi = floatArrayOf(60f, 120f, 800f, 2500f, 7000f, 16000f)
    /** Correction de pente : la musique a naturellement beaucoup moins d'énergie dans les aigus. */
    private val tilt = floatArrayOf(-1.5f, -1f, 0f, 0.5f, 1.5f, 3f)
    /** Part du mouvement (temps forts) face à la puissance, et vitesse de l'enveloppe, par barre. */
    private val moveShare = floatArrayOf(0.4f, 0.38f, 0.35f, 0.35f, 0.38f, 0.45f)
    private val envSpeed = floatArrayOf(0.4f, 0.45f, 0.3f, 0.25f, 0.3f, 0.4f)
    /** Poids de l'attaque (montée brutale d'une capture à l'autre). */
    private val punch = floatArrayOf(0.012f, 0.018f, 0f, 0f, 0.01f, 0.02f)
    /** Barres vives (peu lissées) : infrabasses, boum, aigus. */
    private val sharp = booleanArrayOf(true, true, false, false, false, true)

    private val prev = FloatArray(N)
    private val last = FloatArray(N)
    private val envHi = FloatArray(N) { -200f }
    private val envLo = FloatArray(N) { 200f }
    private val out = FloatArray(N)
    /** Puissance de chaque bande (dB) pour la capture en cours : réécrite en entier à chaque appel. */
    private val db = FloatArray(N)
    private var ref = -200f

    private var n = 0
    private var re = FloatArray(0)
    private var im = FloatArray(0)
    private var window = FloatArray(0)

    /**
     * @param wave forme d'onde du Visualizer (octets non signés, centrés sur 128).
     * @param rateMilliHz fréquence d'échantillonnage donnée par Visualizer (en mHz).
     * @return les 6 bandes, et vrai si le son est audible (pas un silence).
     */
    fun compute(wave: ByteArray, rateMilliHz: Int = 48_000_000): Pair<FloatArray, Boolean> {
        var size = 1
        while (size * 2 <= wave.size) size *= 2
        if (size < 64) return out.copyOf() to false
        if (size != n) {
            n = size; re = FloatArray(n); im = FloatArray(n)
            window = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / (n - 1))).toFloat() }
        }
        // continu retiré : sinon il déborde dans la première case et fausse les infrabasses
        var mean = 0f
        for (i in 0 until n) mean += (wave[i].toInt() and 0xFF)
        mean /= n
        for (i in 0 until n) { re[i] = ((wave[i].toInt() and 0xFF) - mean) / 128f * window[i]; im[i] = 0f }
        fft(re, im)

        val hzPerBin = (rateMilliHz / 1000f).coerceAtLeast(8000f) / n
        val half = n / 2
        var total = 0f
        var edge = 1
        for (b in 0 until N) {
            // sans recouvrement : chaque barre a au moins une case à elle (120–300 Hz n'est pas montré)
            val from = maxOf(edge, Math.round(lo[b] / hzPerBin)).coerceIn(1, half - 1)
            val to = Math.round(hi[b] / hzPerBin).coerceIn(from + 1, half)
            edge = to
            var energy = 0f
            for (k in from until to) energy += re[k] * re[k] + im[k] * im[k]
            total += energy
            val raw = 10f * log10(energy + 1e-3f) + tilt[b]
            db[b] = if (sharp[b]) raw * 0.75f + prev[b] * 0.25f else raw * 0.6f + prev[b] * 0.4f
            prev[b] = raw
        }
        val loud = total > 0.05f

        // gain commun : suit vite le pic, redescend doucement (~3 dB/s à 20 captures/s)
        val top = db.max()
        ref = if (top > ref) top else ref - 0.15f
        for (b in 0 until N) {
            val level = ((db[b] - (ref - RANGE)) / RANGE).coerceIn(0f, 1f)
            // enveloppe de la bande : pic et creux récents, qui se rejoignent en ~1 s
            envHi[b] = maxOf(db[b], envHi[b] - envSpeed[b])
            envLo[b] = minOf(db[b], envLo[b] + envSpeed[b])
            val move = ((db[b] - envLo[b]) / maxOf(envHi[b] - envLo[b], 6f)).coerceIn(0f, 1f)
            val attack = (db[b] - last[b]).coerceAtLeast(0f) * punch[b]
            last[b] = db[b]
            out[b] = (level * (1f - moveShare[b]) + move * moveShare[b] + attack).coerceIn(0f, 1f)
        }
        return out.copyOf() to loud
    }

    /** FFT radix-2 en place (taille puissance de 2). */
    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = re[b] * cr - im[b] * ci
                    val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                    val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    companion object {
        /** Nombre de barres de l'égaliseur. */
        const val N = 6
        private const val RANGE = 28f
    }
}
