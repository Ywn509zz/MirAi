package com.mirai.soma

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.widget.TextView

/** Identité visuelle de Sōma : nuit bleu-violet, cartes en verre sombre, accents violets. */
object Theme {
    const val NIGHT = 0xFF05060E.toInt()
    const val TEXT = 0xFFF2F3FF.toInt()
    const val MUTED = 0x9FDCE2FF.toInt()
    const val LINE = 0x1FDCE4FF
    const val GLASS = 0x8C12141F.toInt()          // carte : verre sombre
    const val GLASS_HI = 0xA61A1D2C.toInt()
    const val USER = 0xB0262E6E.toInt()            // bulle de l'utilisateur
    const val SOMA = 0x8C1B1F3A.toInt()            // bulle de Sōma
    const val LILAC = 0xFFC9A6FF.toInt()

    private var text: Typeface? = null
    private var display: Typeface? = null
    fun text(c: Context): Typeface = text ?: c.resources.getFont(R.font.mirai_text).also { text = it }
    fun display(c: Context): Typeface = display ?: c.resources.getFont(R.font.mirai_display).also { display = it }

    fun dp(c: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.resources.displayMetrics)
    fun dpi(c: Context, v: Float) = dp(c, v).toInt()

    fun glass(c: Context, radius: Float, fill: Int = GLASS, stroke: Int = LINE) = GradientDrawable().apply {
        cornerRadius = dp(c, radius)
        setColor(fill)
        setStroke(dpi(c, 1f), stroke)
    }

    /** Bouton envoyer : dégradé violet. */
    fun violet(c: Context, radius: Float) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR, intArrayOf(0xFFB08CFF.toInt(), 0xFF6F56F5.toInt())
    ).apply { cornerRadius = dp(c, radius) }

    fun label(c: Context, s: CharSequence, size: Float, color: Int = TEXT, bold: Boolean = false) = TextView(c).apply {
        text = s
        setTextColor(color)
        typeface = text(c)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        if (bold) paint.isFakeBoldText = true
    }
}

/**
 * Fond de Sōma : nuit profonde et grandes taches de lumière bleue et violette, très douces.
 * Il vit selon l'état : calme au repos, il s'éveille quand tu écris (chaque lettre l'anime un peu),
 * respire en rythme quand Sōma réfléchit, et ondule quand elle répond.
 */
class SomaBackground(c: Context) : View(c) {
    enum class State { IDLE, TYPING, THINKING, ANSWERING }

    /** Énergie, vitesse de dérive, respiration, poids du bas (champ de saisie), rapprochement vers le centre. */
    private class Look(val energy: Float, val speed: Float, val breath: Float, val low: Float, val gather: Float)
    private val looks = mapOf(
        State.IDLE to Look(0.85f, 0.10f, 0f, 0f, 0f),
        State.TYPING to Look(1.00f, 0.22f, 0f, 1f, 0f),
        State.THINKING to Look(0.95f, 0.45f, 1f, 0.2f, 1f),
        State.ANSWERING to Look(1.12f, 0.30f, 0.25f, 0f, 0.35f),
    )

    var dim = 1f
        set(v) { field = v; invalidate() }
    /** Animation coupée (mode éco) : fond fixe. */
    var still = false
        set(v) { field = v; invalidate() }
    var state = State.IDLE
        set(v) { if (field != v) { field = v; invalidate() } }

    // valeurs courantes, qui glissent vers celles de l'état
    private var energy = 0.85f; private var speed = 0.1f; private var breath = 0f; private var low = 0f; private var gather = 0f
    private var kick = 0f
    private var phase = 0.0
    private var last = 0L

    /** Petit sursaut (une lettre tapée, un mot qui apparaît). */
    fun poke(amount: Float = 0.18f) { kick = (kick + amount).coerceAtMost(0.5f); invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = android.graphics.Matrix()
    private class Blob(val color: Int, val x: Float, val y: Float, val r: Float, val a: Float, val fx: Float, val fy: Float) {
        val shader = RadialGradient(0f, 0f, 1f, intArrayOf(color or 0xFF000000.toInt(), color and 0x00FFFFFF), null, Shader.TileMode.CLAMP)
    }
    private val blobs = listOf(
        Blob(0x6A3BD6, 0.95f, 0.30f, 0.95f, 0.42f, 0.70f, 0.50f),  // violet à droite
        Blob(0x1F57E6, 0.10f, 0.88f, 1.10f, 0.50f, 0.45f, 0.60f),  // bleu en bas
        Blob(0x7B4DFF, 0.75f, 0.70f, 0.70f, 0.28f, 0.90f, 0.75f),
        Blob(0x223A8C, 0.20f, 0.15f, 0.60f, 0.22f, 0.55f, 0.85f),
    )
    private var veil: Shader? = null
    private var veilH = 0f

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last).coerceIn(1, 64)) / 1000f
        last = now
        val t = looks.getValue(state)
        val k = 1f - Math.exp(-dt * 3.0).toFloat() // glissement doux (~0,3 s)
        energy += (t.energy - energy) * k; speed += (t.speed - speed) * k
        breath += (t.breath - breath) * k; low += (t.low - low) * k; gather += (t.gather - gather) * k
        kick *= Math.exp(-dt * 4.0).toFloat()
        phase += dt * speed * 2 * Math.PI

        canvas.drawColor(Theme.NIGHT)
        val pulse = if (still) 0f else (0.5f + 0.5f * Math.sin(now / 1000.0 * 2 * Math.PI * 0.75).toFloat()) * breath
        val e = (if (still) 0.85f else energy) + pulse * 0.28f + kick
        for (i in blobs.indices) {  // boucle par index : aucune allocation par image
            val b = blobs[i]
            val ph = if (still) 0.0 else phase
            var x = b.x + 0.06f * Math.sin(ph * b.fx + i * 1.7).toFloat()
            var y = b.y + 0.05f * Math.cos(ph * b.fy + i * 2.3).toFloat()
            // réflexion : les taches se rapprochent du centre et tournent lentement
            x += (0.5f - x) * 0.35f * gather; y += (0.48f - y) * 0.30f * gather
            // écriture : la lumière monte du bas, vers le champ de saisie
            if (i == 1) y += (1.0f - y) * 0.15f * low
            val r = b.r * (1f + 0.10f * pulse + 0.12f * low * (if (i == 1) 1f else 0f) + 0.08f * kick)
            m.setScale(w * r, w * r); m.postTranslate(w * x, h * y)
            b.shader.setLocalMatrix(m)
            paint.shader = b.shader
            paint.alpha = (b.a * e * dim * 255).toInt().coerceIn(0, 255)
            canvas.drawCircle(w * x, h * y, w * r, paint)
        }
        // Léger voile sombre en haut pour la lisibilité
        if (veil == null || veilH != h) { veilH = h; veil = LinearGradient(0f, 0f, 0f, h * 0.45f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP) }
        paint.shader = veil; paint.alpha = 255
        canvas.drawRect(0f, 0f, w, h * 0.45f, paint)

        // on continue d'animer tant que quelque chose bouge (au repos aussi, mais lentement)
        if (!still) postInvalidateOnAnimation()
    }
}
