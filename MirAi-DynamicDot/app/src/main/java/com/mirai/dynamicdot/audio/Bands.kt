package com.mirai.dynamicdot.audio

import kotlin.math.hypot
import kotlin.math.log10

/**
 * Transforme une FFT (format Visualizer : re/im sur 8 bits) en 4 bandes 0..1 :
 * grosse caisse et infrabasses qui grondent (30–200 Hz), bas-médiums (250 Hz–1 kHz), hauts-médiums (1–4 kHz), aigus (5–16 kHz : cymbales, charleston).
 * Les deux barres du bord sont plus nerveuses : celle de gauche saute sur chaque « boum »,
 * celle de droite sur chaque coup de cymbale.
 *
 * Chaque barre montre la puissance réelle de sa bande, en décibels comme l'oreille, avec un seul gain
 * automatique pour les quatre (le pic récent, toutes bandes confondues) : beaucoup de basses, la barre
 * de gauche est haute ; une cymbale, celle de droite. S'y ajoute le mouvement de la bande dans
 * la dernière seconde (entre son creux et son pic récents), pour que chaque temps fort se voie.
 */
class Bands {
    private val lo = floatArrayOf(30f, 250f, 1000f, 5000f)
    private val hi = floatArrayOf(200f, 1000f, 4000f, 16000f)
    /** Part du mouvement (temps forts) face à la puissance, et vitesse de l'enveloppe, par barre. */
    private val moveShare = floatArrayOf(0.55f, 0.5f, 0.5f, 0.65f)
    private val envSpeed = floatArrayOf(0.55f, 0.3f, 0.3f, 0.5f)
    /** Poids de l'attaque (montée brutale d'une capture à l'autre) : grosse caisse, cymbales. */
    private val punch = floatArrayOf(0.06f, 0f, 0f, 0.05f)
    private val last = FloatArray(4)
    /** Correction de pente : la musique a naturellement beaucoup moins d'énergie dans les aigus. */
    private val tilt = floatArrayOf(0f, 0f, 3f, 6f)
    private val envHi = FloatArray(4)
    private val envLo = FloatArray(4) { 200f }
    private val prev = FloatArray(4)
    private val out = FloatArray(4)
    private var ref = 0f

    /**
     * @param rateMilliHz fréquence d'échantillonnage donnée par Visualizer (en mHz).
     * @return les 4 bandes, et vrai si le son est audible (pas un silence).
     */
    fun compute(fft: ByteArray, rateMilliHz: Int = 48_000_000): Pair<FloatArray, Boolean> {
        val bins = fft.size / 2
        val hzPerBin = (rateMilliHz / 1000f).coerceAtLeast(8000f) / 2f / bins
        var loud = false
        val db = FloatArray(4)
        for (b in 0 until 4) {
            val from = (lo[b] / hzPerBin).toInt().coerceIn(1, bins - 1)
            val to = (hi[b] / hzPerBin).toInt().coerceIn(from + 1, bins)
            var energy = 0f
            for (k in from until to) {
                val m = hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat())
                energy += m * m
            }
            if (energy > 4f) loud = true
            val raw = 10f * log10(energy + 1f) + tilt[b]
            // léger lissage avec la capture précédente (presque aucun sur les bords, plus vifs)
            db[b] = if (b == 0 || b == 3) raw * 0.88f + prev[b] * 0.12f else raw * 0.7f + prev[b] * 0.3f
            prev[b] = raw
        }
        // gain commun : suit vite le pic, redescend doucement (~3 dB/s à 20 captures/s)
        val top = db.max()
        ref = if (top > ref) top else ref - 0.15f
        for (b in 0 until 4) {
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

    private companion object { const val RANGE = 22f }
}
