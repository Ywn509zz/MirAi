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
        Llm.warmUp(context)
        card.alpha = 0f
        card.translationY = Theme.dp(context, 40f)
        card.animate().alpha(1f).translationY(0f).setStartDelay(420).setDuration(420).setInterpolator(spring).start()
        card.postDelayed({
            composer.field.requestFocus()
        }, 500)
    }

    private fun ask(q: String) {
        val conv = conversation
        conv.messages.add(Message(true, q))
        conv.title = q.take(40)
        conv.updated = System.currentTimeMillis()
        store.save(conv)
        // La réponse s'écrit dans le Dot : le panneau s'efface, l'écran reste libre
        DotLink.send(context, conv, "", done = false)
        val app = context.applicationContext
        close()
        // Le Dot reçoit le texte mot à mot, au rythme de l'écriture (au plus ~8 fois par seconde)
        var sent = ""
        var sentAt = 0L
        lateinit var tw: Typewriter
        tw = Typewriter(0xFFFFFFFF.toInt(), onText = {
            val now = android.os.SystemClock.uptimeMillis()
            val p = tw.plain()
            if (p != sent && now - sentAt > 120) { sent = p; sentAt = now; DotLink.send(app, conv, p, done = false) }
        }) { DotLink.send(app, conv, conv.messages.lastOrNull()?.text.orEmpty(), done = true) }
        tw.start()
        Llm.ask(app, conv, q, onPartial = { tw.update(it) }) { r ->
            conv.messages.add(Message(false, r))
            conv.updated = System.currentTimeMillis()
            Store(app).save(conv)
            tw.finish(r)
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
