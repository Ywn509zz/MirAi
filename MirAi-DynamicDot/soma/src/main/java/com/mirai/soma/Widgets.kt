package com.mirai.soma

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Petit bouton carré en verre (≡, ⌕, +, micro…). */
fun glassButton(c: Context, glyph: String, size: Float = 40f, onClick: () -> Unit) = TextView(c).apply {
    text = glyph
    gravity = Gravity.CENTER
    setTextColor(Theme.TEXT)
    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
    background = Theme.glass(c, 13f, Theme.GLASS_HI)
    layoutParams = LinearLayout.LayoutParams(Theme.dpi(c, size), Theme.dpi(c, size))
    setOnClickListener { onClick() }
}

fun logo(c: Context, size: Float) = ImageView(c).apply {
    setImageResource(R.drawable.soma_logo)
    scaleType = ImageView.ScaleType.CENTER_CROP
    clipToOutline = true
    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.BLACK) }
    layoutParams = LinearLayout.LayoutParams(Theme.dpi(c, size), Theme.dpi(c, size))
}

/**
 * Zone « Demander à Sōma » : champ sur plusieurs lignes, puis +, recherche, micro, envoyer.
 * compact = version du panneau (une ligne, boutons à droite).
 */
class Composer(c: Context, compact: Boolean, private val onSend: (String) -> Unit) : LinearLayout(c) {
    val field = EditText(c)
    /** Appelé à chaque lettre tapée (le fond de Sōma réagit). */
    var onTyping: ((String) -> Unit)? = null
    private val send = TextView(c)

    init {
        orientation = if (compact) HORIZONTAL else VERTICAL
        gravity = if (compact) Gravity.CENTER_VERTICAL else Gravity.NO_GRAVITY
        background = Theme.glass(c, if (compact) 26f else 24f, if (compact) 0xE612141F.toInt() else Theme.GLASS)
        val p = Theme.dpi(c, if (compact) 8f else 14f)
        setPadding(p, p, p, p)

        field.apply {
            hint = "Demander à Sōma"
            setHintTextColor(Theme.MUTED)
            setTextColor(Theme.TEXT)
            typeface = Theme.text(c)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            maxLines = if (compact) 3 else 6
            minLines = if (compact) 1 else 2
            setPadding(Theme.dpi(c, 8f), Theme.dpi(c, 6f), Theme.dpi(c, 8f), Theme.dpi(c, 6f))
            setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEND) { submit(); true } else false }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { send.alpha = if (s.isNullOrBlank()) 0.55f else 1f; onTyping?.invoke(s?.toString().orEmpty()) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            })
        }
        send.apply {
            text = "↑"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f)
            paint.isFakeBoldText = true
            background = Theme.violet(c, 13f)
            alpha = 0.55f
            setOnClickListener { submit() }
        }
        val mic = ImageView(c).apply {
            setImageResource(R.drawable.ic_mic)
            scaleType = ImageView.ScaleType.CENTER
            background = Theme.glass(c, 13f, Theme.GLASS_HI)
            layoutParams = LayoutParams(Theme.dpi(c, 40f), Theme.dpi(c, 40f))
            alpha = 0.85f
            setOnClickListener { field.hint = "La voix arrive avec le modèle de Sōma" }
        }

        if (compact) {
            addView(logo(c, 30f).apply { (layoutParams as LayoutParams).marginStart = Theme.dpi(c, 4f) })
            addView(field, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(mic)
            addView(send, LayoutParams(Theme.dpi(c, 40f), Theme.dpi(c, 40f)).apply { marginStart = Theme.dpi(c, 8f) })
        } else {
            addView(field, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val row = LinearLayout(c).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(glassButton(c, "+") { field.hint = "Les pièces jointes arrivent bientôt" })
            row.addView(glassButton(c, "⌕") { field.hint = "La recherche arrive bientôt" }.apply {
                (layoutParams as LayoutParams).marginStart = Theme.dpi(c, 8f)
            })
            row.addView(View(c), LayoutParams(0, 1, 1f))
            row.addView(mic)
            row.addView(send, LayoutParams(Theme.dpi(c, 40f), Theme.dpi(c, 40f)).apply { marginStart = Theme.dpi(c, 8f) })
            addView(row, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Theme.dpi(c, 10f)
            })
        }
    }

    private fun submit() {
        val t = field.text.toString().trim()
        if (t.isEmpty()) return
        field.setText("")
        onSend(t)
    }
}

/** Bulle de message : Sōma à gauche (indigo), toi à droite (violet). */
fun bubble(c: Context, m: Message): View {
    val wrap = FrameLayout(c)
    val t = Theme.label(c, m.text, 15.5f).apply {
        background = Theme.glass(c, 20f, if (m.fromUser) Theme.USER else Theme.SOMA)
        setPadding(Theme.dpi(c, 16f), Theme.dpi(c, 12f), Theme.dpi(c, 16f), Theme.dpi(c, 12f))
        setLineSpacing(0f, 1.18f)
        maxWidth = (c.resources.displayMetrics.widthPixels * 0.78f).toInt()
        setTextIsSelectable(true)
    }
    wrap.addView(t, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        if (m.fromUser) Gravity.END else Gravity.START))
    wrap.setPadding(0, Theme.dpi(c, 5f), 0, Theme.dpi(c, 5f))
    return wrap
}
