package com.mirai.soma

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** L'app Sōma : discuter, retrouver ses conversations, régler l'assistant. */
class MainActivity : Activity() {
    private val store by lazy { Store(this) }
    private val spring = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
    private lateinit var root: FrameLayout
    private lateinit var background: SomaBackground
    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var empty: LinearLayout
    private lateinit var status: TextView
    private lateinit var drawer: LinearLayout
    private lateinit var scrim: View
    private lateinit var recents: LinearLayout
    private lateinit var search: EditText
    private lateinit var assistantCard: LinearLayout
    private var conversation = Store.fresh()

    private fun dp(v: Float) = Theme.dpi(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        root = FrameLayout(this)
        background = SomaBackground(this)
        root.addView(background, match())

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(topBar(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64f)).apply {
            setMargins(dp(14f), 0, dp(14f), 0)
        })
        assistantCard = assistantPrompt()
        column.addView(assistantCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(14f), dp(12f), dp(14f), 0)
        })

        // Conversation (ou accueil quand elle est vide)
        val middle = FrameLayout(this)
        messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        scroll = ScrollView(this).apply { addView(messages); isVerticalScrollBarEnabled = false; clipToPadding = false }
        middle.addView(scroll, match())
        empty = emptyState()
        middle.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        column.addView(middle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        column.addView(Composer(this, compact = false) { ask(it) }.apply {
            onTyping = { t ->
                if (writer == null) {
                    this@MainActivity.background.state = if (t.isBlank()) SomaBackground.State.IDLE else SomaBackground.State.TYPING
                    if (t.isNotBlank()) this@MainActivity.background.poke(0.07f)
                }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(14f), 0, dp(14f), 0)
        })
        status = Theme.label(this, "Sōma est prête · sur l'appareil, sans internet", 12.5f, Theme.MUTED).apply {
            setPadding(dp(18f), dp(10f), dp(18f), 0)
        }
        column.addView(status)
        root.addView(column, match())

        // Menu latéral
        scrim = View(this).apply {
            setBackgroundColor(0x99000000.toInt())
            alpha = 0f
            visibility = View.GONE
            setOnClickListener { showDrawer(false) }
        }
        root.addView(scrim, match())
        drawer = drawerView()
        root.addView(drawer, FrameLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.8f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
        drawer.visibility = View.GONE

        // Barres système : on laisse respirer le contenu
        root.setOnApplyWindowInsetsListener { _, insets ->
            val sys = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            column.setPadding(0, sys.top + dp(6f), 0, sys.bottom + dp(10f))
            drawer.setPadding(dp(18f), sys.top + dp(14f), dp(18f), sys.bottom + dp(14f))
            insets
        }
        setContentView(root)
        applyEco()

        intent.getStringExtra("conversation")?.let { id -> store.all().find { it.id == id }?.let { open(it) } }
        render()
        debugAsk(intent)
    }

    override fun onNewIntent(i: android.content.Intent) {
        super.onNewIntent(i)
        debugAsk(i)
    }

    override fun onDestroy() {
        // activité recréée (rotation, thème…) : l'ancienne animation n'écrit plus dans des vues détachées.
        // La réponse reste enregistrée (Llm.ask → store.save).
        writer?.cancel()
        super.onDestroy()
    }

    /** Test depuis adb (builds de débogage seulement) : am start -n com.mirai.soma/.MainActivity --es ask "…" */
    private fun debugAsk(i: Intent) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            i.getStringExtra("ask")?.let { q -> root.post { ask(q) } }
    }

    override fun onResume() {
        super.onResume()
        val held = getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        assistantCard.visibility = if (held) View.GONE else View.VISIBLE
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawer.visibility == View.VISIBLE) showDrawer(false) else super.onBackPressed()
    }

    private fun match() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    // ---------------------------------------------------------------- barre du haut

    private fun topBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Theme.glass(this@MainActivity, 22f)
            setPadding(dp(12f), 0, dp(12f), 0)
        }
        bar.addView(glassButton(this, "≡") { showDrawer(true) })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(logo(this, 26f))
        bar.addView(Theme.label(this, "Sōma", 19f).apply {
            typeface = Theme.display(this@MainActivity)
            setPadding(dp(10f), 0, 0, 0)
        })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(glassButton(this, "⌕") { showDrawer(true); search.requestFocus() })
        bar.addView(avatar(), LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(8f) })
        return bar
    }

    /** Pastille du profil (barre du haut et menu). */
    private fun avatar() = ImageView(this).apply {
        setImageResource(R.drawable.ic_person)
        scaleType = ImageView.ScaleType.CENTER
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF3B2F7A.toInt(), 0xFF1E2A6B.toInt())).apply {
            shape = GradientDrawable.OVAL
        }
    }

    /** Carte affichée tant que Sōma n'est pas l'assistant du téléphone. */
    private fun assistantPrompt(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Theme.glass(this@MainActivity, 18f, 0x66322A7A)
            setPadding(dp(16f), dp(12f), dp(12f), dp(12f))
        }
        card.addView(Theme.label(this, "Ouvre Sōma d'un appui long sur le bouton latéral", 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(Theme.label(this, "Activer", 14f, Color.WHITE, bold = true).apply {
            background = Theme.violet(this@MainActivity, 14f)
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            setOnClickListener {
                // L'assistant se choisit dans « Applications par défaut » (Android ne permet pas de le demander directement).
                startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
        })
        return card
    }

    // ---------------------------------------------------------------- accueil et messages

    private fun emptyState(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), 0, dp(14f), dp(14f))
        }
        box.addView(Theme.label(this, "Que puis-je faire pour toi ?", 26f).apply {
            typeface = Theme.display(this@MainActivity)
            setPadding(dp(4f), 0, 0, dp(18f))
        })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Theme.glass(this@MainActivity, 22f)
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }
        card.addView(Theme.label(this, "SUGGESTIONS SELON LE CONTEXTE", 11.5f, Theme.MUTED).apply { letterSpacing = 0.06f })
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (s in Brain.suggestions) {
            chips.addView(Theme.label(this, s, 14f).apply {
                background = Theme.glass(this@MainActivity, 18f, Theme.GLASS_HI)
                setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
                setOnClickListener { ask(s) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) })
        }
        card.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        box.addView(card)
        return box
    }

    private fun render() {
        messages.removeAllViews()
        conversation.messages.forEach { messages.addView(bubble(this, it)) }
        empty.visibility = if (conversation.messages.isEmpty()) View.VISIBLE else View.GONE
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** Dernière bulle (réponse en cours d'écriture) mise à jour sans tout redessiner. */
    private fun updateLast(t: CharSequence) {
        val wrap = messages.getChildAt(messages.childCount - 1) as? FrameLayout ?: return
        val tv = wrap.getChildAt(0) as? TextView ?: return
        // La bulle est en largeur WRAP_CONTENT : setText() jette sa mise en page (lineCount retombe à 0).
        // Comparer avec le nombre de lignes après setText revenait donc à « une mise en page existait » :
        // on garde exactement ce comportement (suivre le texte à chaque image), sans la seconde lecture.
        val laidOut = tv.lineCount != 0
        tv.text = t
        // suivre le texte sans voler le focus du champ de saisie
        if (laidOut) scroll.post { scroll.smoothScrollTo(0, messages.height) }
    }

    private var writer: Typewriter? = null

    private fun ask(q: String) {
        val wasEmpty = conversation.messages.isEmpty()
        conversation.messages.add(Message(true, q))
        val conv = conversation
        conv.messages.add(Message(false, "…"))
        val at = conv.messages.size - 1
        writer?.cancel()  // l'ancienne animation est arrêtée pour de bon (la génération précédente peut encore envoyer du texte)
        lateinit var tw: Typewriter
        tw = Typewriter(Theme.TEXT, onText = { t -> if (conv === conversation) updateLast(t) }) {
            if (writer === tw) writer = null
            background.state = SomaBackground.State.IDLE
        }
        tw.onWriting = { background.state = SomaBackground.State.ANSWERING }
        tw.onWord = { background.poke(0.05f) }
        writer = tw
        background.state = SomaBackground.State.THINKING
        tw.start()
        Llm.ask(this, conv, q, onPartial = { t ->
            if (at < conv.messages.size) conv.messages[at] = Message(false, t)
            tw.update(t)
        }) { r ->
            if (at < conv.messages.size) conv.messages[at] = Message(false, r)
            conv.updated = System.currentTimeMillis()
            store.save(conv)
            tw.finish(r)
        }
        if (wasEmpty) conversation.title = q.take(40)
        conversation.updated = System.currentTimeMillis()
        store.save(conversation)
        if (wasEmpty) empty.animate().alpha(0f).setDuration(160).withEndAction { empty.alpha = 1f; render() }.start()
        else {
            render()
            for (i in messages.childCount - 2 until messages.childCount) {
                val v = messages.getChildAt(i) ?: continue
                v.alpha = 0f; v.translationY = dp(14f).toFloat()
                v.animate().alpha(1f).translationY(0f).setStartDelay(((i - messages.childCount + 2) * 120).toLong())
                    .setDuration(280).setInterpolator(spring).start()
            }
        }
        // menu caché : inutile de relire toutes les conversations, showDrawer(true) le fera à l'ouverture
        if (drawer.visibility == View.VISIBLE) refreshRecents()
    }

    private fun open(c: Conversation) {
        conversation = c
        render()
        showDrawer(false)
    }

    // ---------------------------------------------------------------- menu latéral

    private fun drawerView(): LinearLayout {
        val d = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF2080A12.toInt())
            elevation = dp(12f).toFloat()
            isClickable = true
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(logo(this, 34f))
        head.addView(Theme.label(this, "Sōma", 24f).apply {
            typeface = Theme.display(this@MainActivity)
            setPadding(dp(12f), 0, 0, 0)
        })
        d.addView(head)

        fun item(t: String, onClick: () -> Unit) = Theme.label(this, t, 16f).apply {
            setPadding(dp(4f), dp(12f), dp(4f), dp(12f))
            setOnClickListener { onClick() }
        }
        d.addView(item("↗  Nouvelle conversation") { conversation = Store.fresh(); render(); showDrawer(false) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22f) })
        search = EditText(this).apply {
            hint = "⌕  Rechercher des chats"
            setHintTextColor(Theme.MUTED)
            setTextColor(Theme.TEXT)
            typeface = Theme.text(this@MainActivity)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            background = Theme.glass(this@MainActivity, 14f, Theme.GLASS_HI)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = refreshRecents()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        d.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
        val eco = item(ecoLabel()) {}
        eco.setOnClickListener { store.ecoMode = !store.ecoMode; eco.text = ecoLabel(); applyEco() }
        d.addView(eco, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
        d.addView(View(this).apply { setBackgroundColor(Theme.LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply {
            topMargin = dp(12f); bottomMargin = dp(16f)
        })
        d.addView(Theme.label(this, "Récents", 14f, Theme.MUTED, bold = true))
        recents = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        d.addView(ScrollView(this).apply { addView(recents); isVerticalScrollBarEnabled = false },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10f) })

        // Profil
        val profile = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Theme.glass(this@MainActivity, 18f, 0x991A1D3A.toInt())
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
        }
        profile.addView(avatar(), LinearLayout.LayoutParams(dp(42f), dp(42f)))
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12f), 0, 0, 0) }
        names.addView(Theme.label(this, "Sur cet appareil", 15.5f))
        names.addView(Theme.label(this, "Sōma · local, sans compte", 12.5f, Theme.MUTED))
        profile.addView(names)
        d.addView(profile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        // les récents sont remplis par showDrawer(true), juste avant que le menu apparaisse
        return d
    }

    private fun ecoLabel() = if (store.ecoMode) "●  Mode éco visuel (activé)" else "○  Mode éco visuel"

    /** Éco : fond plus sombre, lueur et animations allégées (batterie). */
    private fun applyEco() {
        background.dim = if (store.ecoMode) 0.45f else 1f
        background.still = store.ecoMode
    }

    private fun refreshRecents() {
        if (!::recents.isInitialized) return
        recents.removeAllViews()
        val q = if (::search.isInitialized) search.text.toString().trim().lowercase() else ""
        val list = store.all().filter { q.isEmpty() || it.title.lowercase().contains(q) || it.messages.any { m -> m.text.lowercase().contains(q) } }
        if (list.isEmpty()) {
            recents.addView(Theme.label(this, if (q.isEmpty()) "Aucune conversation pour l'instant." else "Aucun résultat.", 14f, Theme.MUTED))
            return
        }
        for (c in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Theme.glass(this@MainActivity, 14f, if (c.id == conversation.id) 0xB0263080.toInt() else 0x8C1A2050.toInt())
                setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
                setOnClickListener { open(c) }
            }
            card.addView(Theme.label(this, c.title, 15.5f).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
            card.addView(Theme.label(this, c.dateLabel(), 12.5f, Theme.MUTED))
            row.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Theme.label(this, "✕", 16f, Theme.MUTED).apply {
                gravity = Gravity.CENTER
                setOnClickListener {
                    store.delete(c.id)
                    if (c.id == conversation.id) { conversation = Store.fresh(); render() }
                    refreshRecents()
                }
            }, LinearLayout.LayoutParams(dp(40f), dp(40f)))
            recents.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        }
    }

    private fun showDrawer(show: Boolean) {
        val w = drawer.layoutParams.width.toFloat()
        if (show) {
            refreshRecents()
            drawer.visibility = View.VISIBLE; scrim.visibility = View.VISIBLE
            drawer.translationX = -w
            drawer.animate().translationX(0f).setDuration(320).setInterpolator(spring).start()
            scrim.animate().alpha(1f).setDuration(240).start()
        } else {
            drawer.animate().translationX(-w).setDuration(240).withEndAction { drawer.visibility = View.GONE }.start()
            scrim.animate().alpha(0f).setDuration(200).withEndAction { scrim.visibility = View.GONE }.start()
        }
    }
}
