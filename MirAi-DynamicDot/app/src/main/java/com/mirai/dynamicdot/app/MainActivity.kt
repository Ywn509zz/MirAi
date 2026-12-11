package com.mirai.dynamicdot.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.mirai.dynamicdot.dot.Palette
import com.mirai.dynamicdot.glass.GlassSettings

/** Remplacé par `true` par le module quand LSPosed l'a activé pour cette app. */
object ModuleStatus {
    @JvmStatic
    fun isActive(): Boolean = false
}

class MainActivity : Activity() {

    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        TestFeeds.channels(this)
        runTest(intent)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(64), dp(24), dp(40))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(0xFF03041A.toInt())
            addView(col)
        })

        col.addView(text("Dynamic Dot", 32f, Palette.WHITE, bold = true))
        col.addView(text("MirAi", 15f, Palette.LILAC), lp(top = 2))

        val active = ModuleStatus.isActive()
        col.addView(card(
            if (active) "Module actif" else "Module inactif",
            if (active) "Le Dot est dessiné par l'interface système. Si tu viens de l'activer, redémarre le téléphone ou l'interface système."
            else "Active le module dans LSPosed, coche « Interface système » dans sa portée, puis redémarre le téléphone.",
            if (active) Palette.GREEN else Palette.ORANGE
        ), lp(top = 28))

        col.addView(text("Centres MirAi", 20f, Palette.WHITE, bold = true), lp(top = 36))
        col.addView(text("Glisser depuis le haut à gauche : notifications. Depuis le haut à droite : centre de contrôle. " +
            "Appui long dans le centre de contrôle pour ajouter, retirer ou déplacer des commandes.", 14f, Palette.MUTED), lp(top = 6))
        col.addView(switchRow("Remplacer le volet Android", GlassSettings.load(this).panels,
            "Désactivé : le volet Android d'origine revient.") { on ->
            val s = savedGlass().copy(panels = on); GlassSettings.save(this, s); glass = s
        }, lp(top = 10))

        airPodsSection(col)

        appAnimSection(col)

        glassSection(col)

        col.addView(text("Essayer", 20f, Palette.WHITE, bold = true), lp(top = 36))
        col.addView(text("Chaque bouton envoie une fausse notification. Le Dot doit réagir en haut de l'écran.", 14f, Palette.MUTED), lp(top = 6))

        col.addView(button("Lancer une musique") { TestFeeds.startMusic(this) }, lp(top = 18))
        col.addView(button("Simuler un appel entrant") { TestFeeds.incomingCall(this) }, lp(top = 10))
        col.addView(button("Lancer un minuteur de 2 min") { TestFeeds.timer(this, 120) }, lp(top = 10))
        col.addView(button("Recevoir un message") { TestFeeds.notification(this) }, lp(top = 10))
        col.addView(button("Simuler un déverrouillage") { control("unlock") }, lp(top = 10))
        col.addView(button("Activer Sōma (6 s)") { control("soma") { putExtra("on", true); putExtra("seconds", 6) } }, lp(top = 10))
        col.addView(button("Tout arrêter", primary = false) { TestFeeds.stopAll(this) }, lp(top = 10))

        col.addView(text("Après une mise à jour du module", 20f, Palette.WHITE, bold = true), lp(top = 36))
        col.addView(button("Redémarrer l'interface système (root)", primary = false) { restartSystemUi() }, lp(top = 12))
    }

    // ---------------------------------------------------------------- verre liquide

    private var glass = GlassSettings()
    private val saver = Handler(Looper.getMainLooper())
    private val saveNow = Runnable { GlassSettings.save(this, glass) }
    private val glassControls = ArrayList<View>()

    /** Enregistre peu après le dernier changement : le Dot se met à jour en direct. */
    private var preview: com.mirai.dynamicdot.glass.GlassPreview? = null

    private fun update(s: GlassSettings) {
        glass = s
        preview?.settings = s
        glassControls.forEach { it.alpha = if (s.enabled) 1f else 0.4f; it.isEnabled = s.enabled }
        saver.removeCallbacks(saveNow)
        saver.postDelayed(saveNow, 120)
    }

    /** Écrit tout de suite un changement encore en attente d'enregistrement. */
    private fun flushGlass() {
        if (saver.hasCallbacks(saveNow)) { saver.removeCallbacks(saveNow); saveNow.run() }
    }

    /** Réglages enregistrés, relus après avoir écrit le changement en attente (sinon il serait écrasé et perdu). */
    private fun savedGlass(): GlassSettings { flushGlass(); return GlassSettings.load(this) }

    private fun glassSection(col: LinearLayout) {
        glass = GlassSettings.load(this)
        col.addView(text("Liquid Drop", 20f, Palette.WHITE, bold = true), lp(top = 36))
        col.addView(text(
            "Le volet de notifications, les bannières, les réglages rapides, le volume et le menu " +
                "marche/arrêt deviennent des gouttes de verre qui déforment ce qu'il y a derrière. " +
                "Chaque réglage s'applique tout de suite, ici et dans l'interface. Fais glisser la goutte pour l'essayer.",
            14f, Palette.MUTED
        ), lp(top = 6))
        preview = com.mirai.dynamicdot.glass.GlassPreview(this).also { it.settings = glass }
        col.addView(preview, LinearLayout.LayoutParams(-1, dp(190)).apply { topMargin = dp(14) })

        col.addView(switchRow("Activer le Liquid Drop", glass.enabled) { update(glass.copy(enabled = it)) }, lp(top = 14))

        val group = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        group.addView(slider("Transparence", glass.transparency, 100, "%") { update(glass.copy(transparency = it)) })
        group.addView(slider("Flou", glass.blur, 40, "") { update(glass.copy(blur = it)) }, lp(top = 4))
        group.addView(slider("Déformation des bords", glass.refraction, 100, "%") { update(glass.copy(refraction = it)) }, lp(top = 4))
        group.addView(slider("Couleurs sur les bords", glass.dispersion, 100, "%") { update(glass.copy(dispersion = it)) }, lp(top = 4))
        group.addView(slider("Reflet", glass.highlight, 100, "%") { update(glass.copy(highlight = it)) }, lp(top = 4))
        group.addView(text("Où", 16f, Palette.WHITE, bold = true), lp(top = 18))
        group.addView(switchRow("Notifications", glass.notifications, "Volet, bannières et écran verrouillé") { update(glass.copy(notifications = it)) }, lp(top = 4))
        group.addView(switchRow("Réglages rapides", glass.quickSettings) { update(glass.copy(quickSettings = it)) })
        group.addView(switchRow("Volume", glass.volume) { update(glass.copy(volume = it)) })
        group.addView(switchRow("Menu marche/arrêt", glass.powerMenu) { update(glass.copy(powerMenu = it)) })
        col.addView(group, lp(top = 4))
        glassControls += group
        group.alpha = if (glass.enabled) 1f else 0.4f

        col.addView(button("Réglages par défaut", primary = false) {
            saver.removeCallbacks(saveNow)
            glass = GlassSettings(enabled = glass.enabled)
            GlassSettings.save(this, glass)
            recreate()
        }, lp(top = 12))
    }

    override fun onPause() {
        AirPods.listeners -= podsListener
        // Ne pas perdre un réglage modifié juste avant de quitter
        flushGlass()
        super.onPause()
    }

    // ---------------------------------------------------------------- AirPods

    private var podsView: ((AirPods.State) -> Unit)? = null

    private fun airPodsSection(col: LinearLayout) {
        col.addView(text("AirPods", 20f, Palette.WHITE, bold = true), lp(top = 36))
        val status = text("", 14f, Palette.MUTED)
        col.addView(status, lp(top = 6))

        val modes = listOf(2 to "Réduction du bruit", 3 to "Transparence", 4 to "Adaptatif", 1 to "Désactivé")
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chips = HashMap<Int, TextView>()
        for (row in modes.chunked(2)) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEachIndexed { i, (m, label) ->
                val chip = button(label, primary = false) { AirPods.setMode(this, m) }
                chips[m] = chip
                line.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i == 1) leftMargin = dp(10) })
            }
            grid.addView(line, lp(top = 10))
        }
        col.addView(grid, lp(top = 4))

        val spatial = switchRow("Audio spatial", AirPods.load(this).spatial,
            "Son en 3D (Dolby) sur les AirPods, sans suivi de la tête.") { on ->
            AirPods.save(this, AirPods.load(this).copy(spatial = on))
            AirPods.command(this, "airpods_spatial") { putExtra("on", on) }
        }
        col.addView(spatial, lp(top = 10))
        val g = GlassSettings.load(this)
        col.addView(switchRow("Fenêtre à l'ouverture du boîtier", g.podsPopup,
            "Batterie des écouteurs et du boîtier dans le Dot, comme sur iPhone.") { on ->
            update(savedGlass().copy(podsPopup = on))
        })
        col.addView(switchRow("Pause en retirant un écouteur", g.podsEarPause) { on ->
            update(savedGlass().copy(podsEarPause = on))
        })
        if (!CaseBeacon.allowed(this)) {
            col.addView(button("Autoriser la détection du boîtier") {
                requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_SCAN), 41)
            }, lp(top = 10))
            col.addView(text("« Appareils à proximité » : pour voir le boîtier s'ouvrir, même localisation coupée. " +
                "MirAi ne localise jamais le téléphone.", 13f, Palette.MUTED), lp(top = 6))
        }
        col.addView(button("Afficher dans le Dot", primary = false) { control("airpods") }, lp(top = 10))
        col.addView(text("Dans le Dot : appui long sur le Dot quand les AirPods sont connectés. " +
            "Centre de contrôle One UI : touche du crayon, puis faire glisser le bouton « AirPods ».", 13f, Palette.MUTED), lp(top = 10))

        podsView = { s ->
            status.text = if (!s.up) "Non connectés. Ouvre le boîtier près du téléphone."
            else buildString {
                append(s.name)
                val parts = listOfNotNull(
                    s.left.takeIf { it >= 0 }?.let { "G $it %" }, s.right.takeIf { it >= 0 }?.let { "D $it %" },
                    s.case.takeIf { it >= 0 }?.let { "boîtier $it %" })
                if (parts.isNotEmpty()) append(" · ").append(parts.joinToString(" · "))
            }
            for ((m, chip) in chips) {
                val on = s.up && s.mode == m
                chip.alpha = if (s.up) 1f else 0.4f
                chip.setTextColor(if (on) 0xFF080A3D.toInt() else Palette.WHITE)
                (chip.background as? GradientDrawable)?.apply {
                    if (on) { setColor(Palette.WHITE); setStroke(0, 0) } else { setColor(0x00000000); setStroke(dp(1), 0x55DCE4FF) }
                }
            }
            ((spatial.getChildAt(1)) as? Switch)?.let { if (it.isChecked != s.spatial) it.isChecked = s.spatial }
        }
        podsView?.invoke(AirPods.load(this))
    }

    private val podsListener: (AirPods.State) -> Unit = { s -> runOnUiThread { podsView?.invoke(s) } }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 41 && res.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            CaseBeacon.set(this, true)
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        AirPods.listeners += podsListener
        podsView?.invoke(AirPods.load(this))
        AirPods.command(this, "airpods_state")
    }

    // ---------------------------------------------------------------- animations des apps

    private fun appAnimSection(col: LinearLayout) {
        glass = GlassSettings.load(this)
        col.addView(text("Animations des apps", 20f, Palette.WHITE, bold = true), lp(top = 36))
        col.addView(text(
            "Ouverture et fermeture des apps depuis le launcher : l'app grandit depuis son icône avec un " +
                "ressort souple, et se replie vers elle. S'applique à la prochaine ouverture d'app. " +
                "Si le launcher n'est pas activé dans Vector (portée du module), rien ne change.",
            14f, Palette.MUTED
        ), lp(top = 6))
        col.addView(switchRow("Animations façon HyperOS", glass.appAnim,
            "Désactivé : animations d'origine du launcher.") { update(glass.copy(appAnim = it)) }, lp(top = 14))
        col.addView(slider("Vitesse", glass.appAnimSpeed - 50, 150, " %", shift = 50) { update(glass.copy(appAnimSpeed = it + 50)) }, lp(top = 4))
        col.addView(slider("Rebond à la fermeture", glass.appAnimBounce, 100, "%") { update(glass.copy(appAnimBounce = it)) }, lp(top = 4))
    }

    private fun switchRow(label: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(label, 16f, Palette.WHITE))
                if (hint != null) addView(text(hint, 13f, Palette.MUTED))
            }
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Switch(context).apply {
                isChecked = checked
                thumbTintList = ColorStateList.valueOf(Palette.WHITE)
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(Palette.ELECTRIC, 0x55DCE4FF)
                )
                setOnCheckedChangeListener { _, v -> onChange(v) }
            })
        }

    /** [shift] : décalage d'affichage (un curseur 0–150 peut afficher 50–200). */
    private fun slider(label: String, value: Int, max: Int, unit: String, shift: Int = 0, onChange: (Int) -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val v = text("${value + shift}$unit", 15f, Palette.LILAC)
            head.addView(text(label, 15f, Palette.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(v)
            addView(head, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            addView(SeekBar(context).apply {
                this.max = max
                progress = value
                progressTintList = ColorStateList.valueOf(Palette.LILAC)
                thumbTintList = ColorStateList.valueOf(Palette.WHITE)
                progressBackgroundTintList = ColorStateList.valueOf(0x55DCE4FF)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                        v.text = "${p + shift}$unit"
                        if (fromUser) onChange(p)
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }, LinearLayout.LayoutParams(-1, dp(40)))
        }

    /** Envoie une commande au Dot (dans SystemUI). Réservé aux apps signées comme le module. */
    private fun control(what: String, extras: android.content.Intent.() -> Unit = {}) {
        sendBroadcast(android.content.Intent("com.mirai.dynamicdot.action.CONTROL").putExtra("what", what).apply(extras))
    }

    private fun restartSystemUi() {
        try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", "killall com.android.systemui"))
        } catch (t: Throwable) {
            Toast.makeText(this, "Root indisponible : ${t.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun lp(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun card(title: String, body: String, accent: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(0xFF0E0E46.toInt())
            setStroke(dp(1), 0x33DCE4FF)
        }
        addView(text(title, 16f, accent, bold = true))
        addView(text(body, 14f, Palette.MUTED), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    private fun button(label: String, primary: Boolean = true, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(if (primary) 0xFF080A3D.toInt() else Palette.WHITE)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minHeight = dp(52)
        background = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            if (primary) setColor(Palette.WHITE) else { setColor(0x00000000); setStroke(dp(1), 0x55DCE4FF) }
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        textAlignment = View.TEXT_ALIGNMENT_CENTER
    }

    // Lecteur du test « beat » : gardé pour tout le processus (et non par écran), pour qu'il continue quand
    // l'écran est recréé ou quitté, comme avant, mais que « stop » le retrouve et le libère toujours
    private companion object {
        var beat: android.media.MediaPlayer? = null
    }

    override fun onNewIntent(i: android.content.Intent) { super.onNewIntent(i); runTest(i) }

    /** Tests depuis adb : am start -n com.mirai.dynamicdot/.app.MainActivity --es test music|timer|stop */
    private fun runTest(i: android.content.Intent?) {
        for (t in i?.getStringExtra("test").orEmpty().split(',')) when (t) {
            "music" -> TestFeeds.startMusic(this)
            "timer" -> TestFeeds.timer(this, 120)
            "stop" -> { TestFeeds.stopAll(this); beat?.release(); beat = null }
            // vrai son (fichier poussé dans Android/data/com.mirai.dynamicdot/files/beat.wav) pour tester l'égaliseur
            "beat" -> {
                beat?.release()
                val f = java.io.File(getExternalFilesDir(null), "beat.wav")
                var mp: android.media.MediaPlayer? = null
                beat = try {
                    android.media.MediaPlayer().also { mp = it }.apply {
                        setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        setDataSource(f.absolutePath); isLooping = true; prepare(); start()
                    }
                } catch (t: Throwable) {
                    // lecteur créé mais fichier illisible : on le libère au lieu de l'abandonner
                    mp?.release()
                    android.util.Log.w("MiraiDot", "test beat : $t"); null
                }
                android.util.Log.i("MiraiDot", "test beat : ${f.exists()} lecture=${beat?.isPlaying}")
            }
        }
    }
}
