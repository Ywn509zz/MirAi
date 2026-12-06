package com.mirai.soma

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Panneau Sōma : appui long sur le bouton latéral.
 * Lueur d'apparition (maquette n° 1) + zone « Demander à Sōma » en bas de l'écran.
 */
class SomaSession(c: Context) : VoiceInteractionSession(c) {
    private lateinit var glow: SomaGlow
    private lateinit var card: LinearLayout
    private lateinit var answer: TextView
    private lateinit var composer: Composer
    private val store by lazy { Store(context) }
    private val spring = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
    private var conversation = Store.fresh()

    override fun onCreate() {
        super.onCreate()
        // Pas de capture d'écran ni de lecture de l'app ouverte : léger et privé.
        setDisabledShowContext(SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)
        window.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDecorFitsSystemWindows(false)
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        }
    }

    override fun onCreateContentView(): View {
        val c = context
        val root = FrameLayout(c)
        glow = SomaGlow(c).apply { eco = store.ecoMode }
        root.addView(glow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Voile sombre en bas, pour lire la réponse quel que soit l'écran derrière
        root.addView(View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x99000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dpi(c, 320f), Gravity.BOTTOM))

        card = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        answer = Theme.label(c, "", 15.5f).apply {
            background = Theme.glass(c, 22f, 0xE61B1F3A.toInt())
            setPadding(Theme.dpi(c, 16f), Theme.dpi(c, 13f), Theme.dpi(c, 16f), Theme.dpi(c, 13f))
            setLineSpacing(0f, 1.18f)
            visibility = View.GONE
        }
        card.addView(answer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = Theme.dpi(c, 10f)
        })
        composer = Composer(c, compact = true) { ask(it) }
        card.addView(composer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(Theme.label(c, "Continuer dans l'app  ›", 13f, Theme.LILAC).apply {
            gravity = Gravity.END
            setPadding(0, Theme.dpi(c, 10f), Theme.dpi(c, 6f), 0)
            setOnClickListener { openApp() }
        })
        root.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            leftMargin = Theme.dpi(c, 14f); rightMargin = Theme.dpi(c, 14f)
        })
        // Reste au-dessus de la barre de navigation et du clavier
        root.setOnApplyWindowInsetsListener { _, insets ->
            val b = insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.ime()).bottom
            (card.layoutParams as FrameLayout.LayoutParams).bottomMargin = b + Theme.dpi(c, 14f)
            card.requestLayout()
            insets
        }
        // Toucher en dehors : on referme
        root.setOnClickListener { close() }
        card.isClickable = true
        return root
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        conversation = Store.fresh()
        answer.visibility = View.GONE
        glow.play()
        card.alpha = 0f
        card.translationY = Theme.dp(context, 40f)
        card.animate().alpha(1f).translationY(0f).setStartDelay(420).setDuration(420).setInterpolator(spring).start()
        card.postDelayed({
            composer.field.requestFocus()
        }, 500)
    }

    private fun ask(q: String) {
        conversation.messages.add(Message(true, q))
        val r = Brain.reply(q)
        conversation.messages.add(Message(false, r))
        conversation.title = q.take(40)
        conversation.updated = System.currentTimeMillis()
        store.save(conversation)
        answer.text = r
        if (answer.visibility != View.VISIBLE) {
            answer.visibility = View.VISIBLE
            answer.alpha = 0f
            answer.translationY = Theme.dp(context, 12f)
            answer.animate().alpha(1f).translationY(0f).setDuration(280).setInterpolator(spring).start()
        }
    }

    private fun openApp() {
        val i = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("conversation", conversation.id)
        startAssistantActivity(i)
        hide()
    }

    private fun close() {
        (context.getSystemService(InputMethodManager::class.java))?.hideSoftInputFromWindow(card.windowToken, 0)
        card.animate().alpha(0f).translationY(Theme.dp(context, 30f)).setStartDelay(0).setDuration(220).start()
        glow.leave { hide() }
    }

    override fun onBackPressed() = close()

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) { close(); return true }
        return super.onKeyDown(keyCode, event)
    }
}
