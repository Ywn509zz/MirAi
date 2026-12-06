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
    const val VIOLET = 0xFF8E6BFF.toInt()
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
 * Fond de Sōma : nuit profonde et grandes taches de lumière bleue et violette, très douces
 * (même ambiance que l'ancienne app, calculée au lieu d'une image).
 */
class SomaBackground(c: Context) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var dim = 1f
        set(v) { field = v; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        canvas.drawColor(Theme.NIGHT)
        fun blob(x: Float, y: Float, r: Float, color: Int, a: Float) {
            val c = Color.argb((a * dim * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
            paint.shader = RadialGradient(x, y, r, intArrayOf(c, Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))),
                null, Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, r, paint)
        }
        blob(w * 0.95f, h * 0.30f, w * 0.95f, 0xFF6A3BD6.toInt(), 0.42f)   // violet à droite
        blob(w * 0.10f, h * 0.88f, w * 1.10f, 0xFF1F57E6.toInt(), 0.50f)   // bleu en bas
        blob(w * 0.75f, h * 0.70f, w * 0.70f, 0xFF7B4DFF.toInt(), 0.28f)
        blob(w * 0.20f, h * 0.15f, w * 0.60f, 0xFF223A8C.toInt(), 0.22f)
        // Léger voile sombre en haut pour la lisibilité
        paint.shader = LinearGradient(0f, 0f, 0f, h * 0.45f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h * 0.45f, paint)
    }
}
