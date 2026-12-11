package com.mirai.dynamicdot.station

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.database.ContentObserver
import android.provider.Settings
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.mirai.dynamicdot.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bureau du Mode Station : affiché sur l'écran virtuel que le Mac montre.
 * Fond MirAi, barre du haut, dock en verre, menu d'apps avec recherche.
 * Chaque app s'ouvre dans une fenêtre placée par le bureau (cascade).
 */
class DesktopActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var clock: TextView
    private lateinit var menu: LinearLayout
    private lateinit var grid: GridLayout
    private lateinit var search: EditText

    /** App du menu, avec son libellé lu une seule fois (le relire charge les ressources de l'app). */
    private class App(val info: LauncherActivityInfo, val label: String) {
        val key = label.lowercase()
    }
    private var apps: List<App> = emptyList()
    private var cascade = 0
    /** Apps qui ont une fenêtre ouverte sur la Station (publié par le serveur Station). */
    private var running: List<String> = emptyList()
    private val tasksObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = readRunning()
    }

    // Polices MirAi (Varela Round pour le texte, Unbounded pour la marque) : le bureau est
    // identique sur tous les téléphones, quelle que soit la police du système.
    private val textFont: Typeface by lazy { resources.getFont(R.font.mirai_text) }
    private val displayFont: Typeface by lazy { resources.getFont(R.font.mirai_display) }
    private val iconCache = HashMap<String, Drawable>()

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun dp(v: Int) = dp(v.toFloat()).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        root = FrameLayout(this)
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.station_wallpaper)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, match())
        root.addView(View(this).apply { setBackgroundColor(0x55030418) }, match())

        root.addView(topBar(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30), Gravity.TOP))
        menu = appMenu()
        menu.visibility = View.GONE
        root.addView(menu, FrameLayout.LayoutParams(dp(560), dp(440), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(84)
        })
        root.addView(dock(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(60),
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })

        // Clic sur le fond : ferme le menu
        root.setOnClickListener { closeMenu() }
        setContentView(root)
        tick()
    }

    override fun onResume() {
        super.onResume()
        loadApps()
    }

    override fun onStart() {
        super.onStart()
        contentResolver.registerContentObserver(Settings.Global.getUriFor(TASKS_KEY), false, tasksObserver)
        readRunning()
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(tasksObserver)
        super.onStop()
    }

    // L'horloge se replanifie sans fin : sans ceci, chaque bureau fermé (fin de session)
    // resterait en mémoire, gardé par le Looper principal.
    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun readRunning() {
        val now = Settings.Global.getString(contentResolver, TASKS_KEY).orEmpty()
            .split(',').filter { it.isNotBlank() }
        if (now == running) return
        running = now
        if (apps.isNotEmpty()) buildDock()
    }

    companion object {
        const val TASKS_KEY = "mirai_station_tasks"
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        cascade = 0
    }

    // Le bureau est l'écran d'accueil de la Station : Retour ne le ferme pas.
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { closeMenu() }

    private fun match() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun glass(radius: Float, alpha: Int = 0x8C) = GradientDrawable().apply {
        cornerRadius = radius
        setColor(Color.argb(alpha, 18, 16, 48))
        setStroke(dp(1), Color.argb(0x2E, 220, 228, 255))
    }

    // Tailles en dp (pas en sp) : la taille de police réglée sur le téléphone ne change pas le bureau.
    private fun label(text: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        this.text = text
        typeface = textFont
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        isSingleLine = true
    }

    // MARK: Barre du haut

    private fun topBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            setBackgroundColor(0x66030418)
        }
        bar.addView(label("MirAi", 12.5f).apply { typeface = displayFont })
        bar.addView(label("  Station", 13f, 0xADDCE4FF.toInt()))
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        clock = label("", 13f)
        bar.addView(clock)
        return bar
    }

    private val clockFormat by lazy { SimpleDateFormat("EEE d MMM  HH:mm", Locale.getDefault()) }

    private fun tick() {
        clock.text = clockFormat.format(Date())
        ui.postDelayed({ tick() }, 10_000)
    }

    // MARK: Dock

    private val pinned = listOf(
        "com.android.chrome", "org.lineageos.jelly", "com.sec.android.app.sbrowser", "app.vanadium.browser",
        "com.google.android.apps.nbu.files", "com.android.documentsui", "com.sec.android.app.myfiles",
        "com.android.settings",
        "com.google.android.apps.messaging", "com.android.messaging", "com.samsung.android.messaging",
        "com.google.android.apps.photos", "org.lineageos.glimpse", "com.sec.android.gallery3d",
        "org.lineageos.eleven", "com.spotify.music", "com.google.android.youtube",
    )
    private lateinit var dockApps: LinearLayout

    private fun dock(): View {
        val d = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            background = glass(dp(22f))
        }
        val all = ImageView(this).apply {
            setImageResource(R.drawable.station_grid)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = GradientDrawable().apply { cornerRadius = dp(14f); setColor(0x33D88CFF) }
            setOnClickListener { if (menu.visibility == View.VISIBLE) closeMenu() else showMenu(true) }
        }
        d.addView(all, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(6) })
        dockApps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        d.addView(dockApps)
        return d
    }

    private fun appIcon(app: App, size: Int, open: Boolean): View {
        val info = app.info
        val frame = FrameLayout(this)
        frame.addView(ImageView(this).apply {
            setImageDrawable(icon(info))
            setPadding(dp(5), dp(5), dp(5), dp(5))
            contentDescription = app.label
            tooltipText = app.label
            background = GradientDrawable().apply { cornerRadius = dp(12f); setColor(Color.TRANSPARENT) }
            setOnHoverListener { v, e ->
                (v.background as GradientDrawable).setColor(
                    if (e.action == MotionEvent.ACTION_HOVER_EXIT) Color.TRANSPARENT else 0x26FFFFFF)
                false
            }
            setOnClickListener { launch(info) }
        }, FrameLayout.LayoutParams(size, size))
        // Point sous l'icône : l'app a une fenêtre ouverte.
        if (open) frame.addView(View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFD88CFF.toInt()) }
        }, FrameLayout.LayoutParams(dp(5), dp(5), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = -dp(1)
        })
        frame.layoutParams = LinearLayout.LayoutParams(size, size + dp(4))
        return frame
    }

    /**
     * Icône redessinée avec la forme MirAi (carré arrondi) : Samsung et LineageOS
     * appliquent chacun leur propre forme, le bureau les rend identiques.
     */
    private fun icon(info: LauncherActivityInfo): Drawable {
        val key = info.componentName.flattenToShortString()
        iconCache[key]?.let { return it }
        val src = info.getIcon(0)
        val size = dp(96)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = size * 0.23f
        val clip = Path().apply { addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), r, r, Path.Direction.CW) }
        if (src is AdaptiveIconDrawable) {
            // Calques 108 dp dont seuls les 72 dp centraux sont « sûrs » : on agrandit de 1/0,75 et on recadre.
            c.clipPath(clip)
            val pad = (size * 0.25f).toInt()
            for (layer in listOf(src.background, src.foreground)) {
                layer ?: continue
                layer.setBounds(-pad, -pad, size + pad, size + pad)
                layer.draw(c)
            }
        } else {
            // Ancienne icône : posée telle quelle sur une tuile claire de même forme.
            c.clipPath(clip)
            c.drawColor(0xFFF4F2FA.toInt())
            val inset = (size * 0.12f).toInt()
            src.setBounds(inset, inset, size - inset, size - inset)
            src.draw(c)
        }
        val d = BitmapDrawable(resources, bmp)
        iconCache[key] = d
        return d
    }

    // MARK: Menu des apps

    private fun appMenu(): LinearLayout {
        val m = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
            background = glass(dp(22f), 0xD0)
            isClickable = true
        }
        search = EditText(this).apply {
            hint = "Rechercher une app"
            setHintTextColor(0x99DCE4FF.toInt())
            setTextColor(Color.WHITE)
            typeface = textFont
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            showSoftInputOnFocus = false
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(12f); setColor(0x1FFFFFFF) }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = fillGrid()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            setOnEditorActionListener { _, _, _ -> filtered().firstOrNull()?.let { launch(it.info) }; true }
        }
        m.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        grid = GridLayout(this).apply { columnCount = 5 }
        val scroll = ScrollView(this).apply { addView(grid); isVerticalScrollBarEnabled = false }
        m.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
        return m
    }

    /** Fermer le menu sans lancer d'app : le bureau repasse derrière les fenêtres. */
    private fun closeMenu() {
        val wasOpen = menu.visibility == View.VISIBLE
        showMenu(false)
        if (wasOpen && hasWindows()) ui.postDelayed({ moveTaskToBack(true) }, 150)
    }

    private fun hasWindows() = running.isNotEmpty()

    private fun showMenu(show: Boolean) {
        if (show == (menu.visibility == View.VISIBLE)) return
        if (show) {
            // Le menu passe devant les fenêtres ouvertes (le bureau est toujours au fond).
            if (hasWindows()) getSystemService(ActivityManager::class.java).moveTaskToFront(taskId, 0)
            search.setText("")
            fillGrid()
            menu.visibility = View.VISIBLE
            menu.alpha = 0f
            menu.translationY = dp(16f)
            menu.animate().alpha(1f).translationY(0f).setDuration(180).start()
            search.requestFocus()
        } else {
            menu.animate().alpha(0f).translationY(dp(12f)).setDuration(140)
                .withEndAction { menu.visibility = View.GONE }.start()
        }
    }

    // Taper au clavier n'importe où ouvre le menu et lance la recherche.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (menu.visibility != View.VISIBLE && event.action == KeyEvent.ACTION_DOWN &&
            event.isPrintingKey && !event.isCtrlPressed) {
            showMenu(true)
        }
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) closeMenu()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun filtered(): List<App> {
        val q = search.text.toString().trim().lowercase()
        return if (q.isEmpty()) apps else apps.filter { it.key.contains(q) }
    }

    private fun fillGrid() {
        grid.removeAllViews()
        val cell = dp(100)
        for (app in filtered()) {
            val info = app.info
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, dp(8))
                background = GradientDrawable().apply { cornerRadius = dp(14f); setColor(Color.TRANSPARENT) }
                setOnHoverListener { v, e ->
                    (v.background as GradientDrawable).setColor(
                        if (e.action == MotionEvent.ACTION_HOVER_EXIT) Color.TRANSPARENT else 0x1FFFFFFF)
                    false
                }
                setOnClickListener { launch(info) }
            }
            item.addView(ImageView(this).apply { setImageDrawable(icon(info)) },
                LinearLayout.LayoutParams(dp(44), dp(44)))
            item.addView(label(app.label, 11.5f).apply {
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(6), dp(4), 0)
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(cell, ViewGroup.LayoutParams.WRAP_CONTENT))
            grid.addView(item, GridLayout.LayoutParams().apply { width = cell })
        }
    }

    private fun loadApps() {
        val la = getSystemService(LauncherApps::class.java)
        // Libellé lu une fois par app (le tri le relisait à chaque comparaison) ; même ordre.
        apps = la.getActivityList(null, Process.myUserHandle())
            .filter { it.componentName.packageName != packageName }
            .map { App(it, it.label.toString()) }
            .sortedBy { it.key }
        buildDock()
        if (menu.visibility == View.VISIBLE) fillGrid()
    }

    /** Dock : apps épinglées, puis (après un trait) les autres apps ouvertes. */
    private fun buildDock() {
        dockApps.removeAllViews()
        val byPkg = apps.associateBy { it.info.componentName.packageName }
        val seen = HashSet<String>()
        val shown = HashSet<String>()
        for (pkg in pinned) {
            val app = byPkg[pkg] ?: continue
            // Une seule app par rôle (navigateur, fichiers…) : on garde la première trouvée.
            val role = pinned.indexOf(pkg).let { i -> when { i < 4 -> "web"; i < 7 -> "files"; i < 8 -> "settings"
                i < 11 -> "sms"; i < 14 -> "photos"; else -> pkg } }
            if (!seen.add(role)) continue
            dockApps.addView(appIcon(app, dp(46), pkg in running))
            shown.add(pkg)
        }
        val extra = running.filter { it !in shown }.mapNotNull { byPkg[it] }
        if (extra.isNotEmpty()) {
            dockApps.addView(View(this).apply { setBackgroundColor(0x33DCE4FF) },
                LinearLayout.LayoutParams(dp(1), dp(30)).apply {
                    gravity = Gravity.CENTER_VERTICAL; marginStart = dp(6); marginEnd = dp(6)
                })
            extra.forEach { dockApps.addView(appIcon(it, dp(46), true)) }
        }
    }

    // MARK: Fenêtres

    /** Ouvre l'app dans une fenêtre sur cet écran, en cascade. */
    private fun launch(info: LauncherActivityInfo) {
        showMenu(false)
        val w = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val top = dp(30)
        val bottom = dp(84)
        val ww = (w * 0.58f).toInt().coerceAtLeast(dp(420))
        val wh = ((h - top - bottom) * 0.86f).toInt()
        val step = dp(28)
        val ox = (w - ww) / 2 - step * 2 + step * (cascade % 5)
        val oy = top + dp(12) + step * (cascade % 5) / 2
        cascade++

        val opts = ActivityOptions.makeBasic()
        opts.launchDisplayId = display?.displayId ?: 0
        opts.setLaunchBounds(Rect(ox, oy, ox + ww, oy + wh))
        try {
            // Caché : WINDOWING_MODE_FREEFORM = 5
            ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                .invoke(opts, 5)
        } catch (_: Exception) {}
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = info.componentName
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        try {
            startActivity(intent, opts.toBundle())
        } catch (e: Exception) {
            android.util.Log.w("MirAiStation", "lancement impossible ${info.componentName}", e)
        }
    }
}
