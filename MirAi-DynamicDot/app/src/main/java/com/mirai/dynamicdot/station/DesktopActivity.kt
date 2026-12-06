package com.mirai.dynamicdot.station

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Color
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
    private var apps: List<LauncherActivityInfo> = emptyList()
    private var cascade = 0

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
        root.setOnClickListener { showMenu(false) }
        setContentView(root)
        tick()
    }

    override fun onResume() {
        super.onResume()
        loadApps()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        cascade = 0
    }

    // Le bureau est l'écran d'accueil de la Station : Retour ne le ferme pas.
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { showMenu(false) }

    private fun match() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun glass(radius: Float, alpha: Int = 0x8C) = GradientDrawable().apply {
        cornerRadius = radius
        setColor(Color.argb(alpha, 18, 16, 48))
        setStroke(dp(1), Color.argb(0x2E, 220, 228, 255))
    }

    private fun label(text: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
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
        bar.addView(label("MirAi", 13f).apply { paint.isFakeBoldText = true })
        bar.addView(label("  Station", 13f, 0xADDCE4FF.toInt()))
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        clock = label("", 13f)
        bar.addView(clock)
        return bar
    }

    private fun tick() {
        clock.text = SimpleDateFormat("EEE d MMM  HH:mm", Locale.getDefault()).format(Date())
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
            setOnClickListener { showMenu(menu.visibility != View.VISIBLE) }
        }
        d.addView(all, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(6) })
        dockApps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        d.addView(dockApps)
        return d
    }

    private fun appIcon(info: LauncherActivityInfo, size: Int): ImageView = ImageView(this).apply {
        setImageDrawable(info.getBadgedIcon(0))
        setPadding(dp(5), dp(5), dp(5), dp(5))
        contentDescription = info.label
        background = GradientDrawable().apply { cornerRadius = dp(12f); setColor(Color.TRANSPARENT) }
        setOnHoverListener { v, e ->
            (v.background as GradientDrawable).setColor(
                if (e.action == MotionEvent.ACTION_HOVER_EXIT) Color.TRANSPARENT else 0x26FFFFFF)
            false
        }
        setOnClickListener { launch(info) }
        layoutParams = LinearLayout.LayoutParams(size, size)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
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
            setOnEditorActionListener { _, _, _ -> filtered().firstOrNull()?.let { launch(it) }; true }
        }
        m.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        grid = GridLayout(this).apply { columnCount = 5 }
        val scroll = ScrollView(this).apply { addView(grid); isVerticalScrollBarEnabled = false }
        m.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
        return m
    }

    private fun showMenu(show: Boolean) {
        if (show == (menu.visibility == View.VISIBLE)) return
        if (show) {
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
            if (event.action == KeyEvent.ACTION_UP) showMenu(false)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun filtered(): List<LauncherActivityInfo> {
        val q = search.text.toString().trim().lowercase()
        return if (q.isEmpty()) apps else apps.filter { it.label.toString().lowercase().contains(q) }
    }

    private fun fillGrid() {
        grid.removeAllViews()
        val cell = dp(100)
        for (info in filtered()) {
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
            item.addView(ImageView(this).apply { setImageDrawable(info.getBadgedIcon(0)) },
                LinearLayout.LayoutParams(dp(44), dp(44)))
            item.addView(label(info.label.toString(), 11.5f).apply {
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(6), dp(4), 0)
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(cell, ViewGroup.LayoutParams.WRAP_CONTENT))
            grid.addView(item, GridLayout.LayoutParams().apply { width = cell })
        }
    }

    private fun loadApps() {
        val la = getSystemService(LauncherApps::class.java)
        apps = la.getActivityList(null, Process.myUserHandle())
            .filter { it.componentName.packageName != packageName }
            .sortedBy { it.label.toString().lowercase() }
        dockApps.removeAllViews()
        val byPkg = apps.associateBy { it.componentName.packageName }
        val seen = HashSet<String>()
        for (pkg in pinned) {
            val info = byPkg[pkg] ?: continue
            // Une seule app par rôle (navigateur, fichiers…) : on garde la première trouvée.
            val role = pinned.indexOf(pkg).let { i -> when { i < 4 -> "web"; i < 7 -> "files"; i < 8 -> "settings"
                i < 11 -> "sms"; i < 14 -> "photos"; else -> pkg } }
            if (!seen.add(role)) continue
            dockApps.addView(appIcon(info, dp(46)))
        }
        if (menu.visibility == View.VISIBLE) fillGrid()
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
