package com.mirai.soma

import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Choreographer

/**
 * Fait apparaître la réponse de Sōma comme si elle l'écrivait : un temps de réflexion (le modèle prend de l'avance),
 * puis le texte arrive à un rythme régulier, avec un fondu sur les dernières lettres.
 * Le rythme suit le modèle : il ralentit s'il rattrape la génération, accélère s'il prend du retard.
 *
 * [onText] reçoit le texte visible (avec les couleurs du fondu) à chaque image, sur le fil principal.
 * Avec [styled] à false (le Dot n'utilise que [plain]), le texte coloré n'est pas construit : [onText]
 * reçoit "" à chaque image, puis le texte complet à la fin.
 */
class Typewriter(
    private val color: Int,
    private val hold: Long = 2000,
    private val styled: Boolean = true,
    private val onText: (CharSequence) -> Unit,
    private val onEnd: () -> Unit = {},
) : Choreographer.FrameCallback {
    /** Le premier mot apparaît (fin de la réflexion). */
    var onWriting: (() -> Unit)? = null
    /** Un mot de plus est apparu. */
    var onWord: (() -> Unit)? = null
    private var writing = false
    private var words = 0
    private var target = ""
    private var done = false
    private var shown = 0f
    private val startedAt = SystemClock.uptimeMillis()
    private var lastFrame = 0L
    private var running = false
    private var finished = false

    /** Lance l'animation de réflexion avant même le premier mot. */
    fun start() = kick()

    /** Texte généré jusqu'ici. */
    fun update(t: String) { target = t; kick() }

    /** Réponse complète. */
    fun finish(t: String) { target = t; done = true; kick() }

    /**
     * Arrête définitivement l'animation (une nouvelle question commence, l'écran se ferme…) :
     * les update()/finish() qui arrivent encore de l'ancienne génération sont ignorés.
     */
    fun cancel() { running = false; finished = true; Choreographer.getInstance().removeFrameCallback(this) }

    private fun kick() {
        if (running || finished) return
        running = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameNs: Long) {
        if (!running) return
        val now = frameNs / 1_000_000
        val dt = if (lastFrame == 0L) 16f else (now - lastFrame).coerceIn(1, 64).toFloat()
        lastFrame = now
        // texte vide mais réponse terminée : on sort de la réflexion (sinon la boucle ne finirait jamais)
        if (SystemClock.uptimeMillis() - startedAt < hold || (target.isEmpty() && !done)) {
            onText(if (styled) thinking(now) else "")
            Choreographer.getInstance().postFrameCallback(this); return
        }

        val backlog = target.length - shown
        if (backlog > 0f) {
            // lettres par seconde : environ 30, plus vite si le modèle a beaucoup d'avance,
            // et on ralentit en approchant de ce qui est déjà généré pour ne jamais s'arrêter net
            var rate = 30f + backlog * if (done) 1.4f else 0.7f
            if (!done && backlog < 10f) rate *= backlog / 10f
            shown = (shown + rate * dt / 1000f).coerceAtMost(target.length.toFloat())
        }
        if (!writing) { writing = true; onWriting?.invoke() }
        val n = shown.toInt().coerceIn(0, target.length)
        var w = 0; for (i in 0 until n) if (target[i] == ' ') w++
        if (w != words) { words = w; onWord?.invoke() }
        onText(if (styled) render() else "")
        if (done && shown >= target.length) {
            running = false; finished = true
            onText(target)
            onEnd()
            return
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** Trois points qui respirent l'un après l'autre, pendant que Sōma réfléchit. */
    private fun thinking(now: Long): CharSequence {
        val sb = SpannableStringBuilder("● ● ●")
        for (k in 0 until 3) {
            val ph = ((now - startedAt) / 1000.0 * 2 * Math.PI * 0.9 - k * 0.9)
            val a = (0.25 + 0.75 * (0.5 + 0.5 * Math.sin(ph))).toFloat()
            val alpha = (((color ushr 24) and 0xFF) * a).toInt()
            sb.setSpan(ForegroundColorSpan((color and 0xFFFFFF) or (alpha shl 24)), k * 2, k * 2 + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private fun render(): CharSequence {
        val n = shown.toInt().coerceIn(0, target.length)
        val sb = SpannableStringBuilder(target, 0, n)
        // fondu des dernières lettres : de transparent (la plus récente) à opaque
        val fade = minOf(FADE, n)
        val frac = shown - n
        for (k in 0 until fade) {
            val i = n - 1 - k
            val a = ((k + 1 - frac) / (FADE + 1)).coerceIn(0f, 1f)
            if (a >= 0.999f) continue
            val alpha = (((color ushr 24) and 0xFF) * a).toInt()
            sb.setSpan(ForegroundColorSpan((color and 0xFFFFFF) or (alpha shl 24)), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /** Texte visible sans fondu, coupé au dernier mot complet (pour le Dot). */
    fun plain(): String {
        val n = shown.toInt().coerceIn(0, target.length)
        if (n >= target.length) return target
        val cut = target.lastIndexOf(' ', n).takeIf { it > 0 } ?: return ""
        return target.substring(0, cut)
    }

    companion object { private const val FADE = 12 }
}
