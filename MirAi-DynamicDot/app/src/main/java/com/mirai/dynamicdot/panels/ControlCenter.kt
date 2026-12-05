package com.mirai.dynamicdot.panels

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.max

/**
 * Centre de contrôle façon iOS 26 : une grille de composants en verre, personnalisable.
 * Appui long (ou bouton « + ») : mode édition. On retire avec « − », on déplace en glissant,
 * on ajoute avec « Ajouter une commande ». La disposition est mémorisée.
 */
@SuppressLint("ViewConstructor")
class ControlCenter(ctx: Context, private val backdrop: PanelBackdrop, private val pm: PanelManager) :
    FrameLayout(ctx), PanelContent {

    private val prefs = ctx.getSharedPreferences("mirai_control_center", Context.MODE_PRIVATE)
    private val order: MutableList<String> = (prefs.getString("layout", null)?.split(",")?.filter { Modules.byId(it) != null }
        ?: Modules.default).toMutableList()
    private val grid = Grid(ctx)
    private val views = LinkedHashMap<String, ModuleView>()
    private val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; isFillViewport = true }
    private val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val editBtn = roundButton(Ico.Kind.PLUS) { setEditing(!editing) }
    private val addBtn = GlassBox(ctx, backdrop, dp(22f))
    private var editing = false
    private var picker: View? = null
    private val tick = object : Runnable { override fun run() { views.values.forEach { it.refresh() }; postDelayed(this, 1500) } }

    init {
        Modules.onLaunch = { pm.close() }
        val top = resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dpi(28f) }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(22f), top + dpi(18f), dpi(22f), dpi(40f)) }
        bar.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(editBtn, LinearLayout.LayoutParams(dpi(40f), dpi(40f)))
        col.addView(bar, LinearLayout.LayoutParams(-1, dpi(40f)))
        col.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(18f) })
        addBtn.addView(label(ctx, "Ajouter une commande", 15f, Tone.WHITE, weight = 600).apply { gravity = Gravity.CENTER }, LayoutParams(-1, -1))
        addBtn.setOnClickListener { showPicker() }
        addBtn.visibility = GONE
        col.addView(addBtn, LinearLayout.LayoutParams(dpi(230f), dpi(46f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(26f) })
        scroll.addView(col, ViewGroup.LayoutParams(-1, -2))
        addView(scroll, LayoutParams(-1, -1))
        // Toucher à côté des composants : on referme (hors édition)
        col.setOnClickListener { if (!editing) pm.close() }
        order.forEach { addModule(it) }
        post(tick)
    }

    private fun roundButton(kind: Ico.Kind, onClick: () -> Unit) = GlassBox(context, backdrop, 999f).apply {
        addView(ImageView(context).apply { setImageDrawable(Ico(kind, Tone.WHITE)); setPadding(dpi(10f), dpi(10f), dpi(10f), dpi(10f)) }, LayoutParams(-1, -1))
        setOnClickListener { onClick() }
    }

    // ---------------------------------------------------------------- composants

    private fun addModule(id: String) {
        val spec = Modules.byId(id) ?: return
        val v = spec.make(context, backdrop, pm.system)
        v.tag = id
        v.setOnLongClickListener { if (!editing) setEditing(true); true }
        views[id] = v
        grid.addView(v)
        v.refresh()
    }

    private fun save() = prefs.edit().putString("layout", order.joinToString(",")).apply()

    private fun remove(id: String) {
        order.remove(id); save()
        views.remove(id)?.let { it.release(); grid.removeView(it) }
        grid.badges.remove(id)?.let { grid.removeView(it) }
        grid.requestLayout()
    }

    private fun add(id: String) {
        if (id in order) return
        order += id; save()
        addModule(id)
        if (editing) grid.addBadge(id)
    }

    private fun setEditing(on: Boolean) {
        editing = on
        views.values.forEach { it.editing = on; it.animate().scaleX(if (on) 0.94f else 1f).scaleY(if (on) 0.94f else 1f).setDuration(200).start() }
        editBtn.removeAllViews()
        editBtn.addView(if (on) label(context, "OK", 15f, Tone.WHITE, weight = 700).apply { gravity = Gravity.CENTER }
        else ImageView(context).apply { setImageDrawable(Ico(Ico.Kind.PLUS, Tone.WHITE)); setPadding(dpi(10f), dpi(10f), dpi(10f), dpi(10f)) },
            LayoutParams(-1, -1))
        addBtn.visibility = if (on) VISIBLE else GONE
        if (on) order.forEach { grid.addBadge(it) } else grid.clearBadges()
    }

    /** Liste des composants qu'on peut encore ajouter. */
    private fun showPicker() {
        hidePicker()
        val sheet = GlassBox(context, backdrop, dp(30f)).apply { tint = 0xD0181820.toInt() }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(18f), dpi(18f), dpi(18f), dpi(18f)) }
        col.addView(label(context, "Ajouter une commande", 20f, Tone.WHITE, weight = 700))
        val left = Modules.all.filter { it.id !in order }
        if (left.isEmpty()) col.addView(label(context, "Tout est déjà dans le centre de contrôle.", 15f, Tone.FAINT), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(14f) })
        left.forEach { spec ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dpi(10f), 0, dpi(10f))
                addView(ImageView(context).apply {
                    setImageDrawable(Ico(spec.icon, Tone.WHITE)); setPadding(dpi(8f), dpi(8f), dpi(8f), dpi(8f))
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
                }, LinearLayout.LayoutParams(dpi(40f), dpi(40f)))
                addView(label(context, spec.name, 16f, Tone.WHITE, weight = 500), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dpi(14f) })
                addView(label(context, "${spec.w}×${spec.h}", 13f, Tone.FAINT))
                setOnClickListener { add(spec.id); hidePicker() }
            }
            col.addView(row)
        }
        sheet.addView(ScrollView(context).apply { addView(col) }, LayoutParams(-1, -2))
        sheet.setOnClickListener { }
        val shade = FrameLayout(context).apply {
            setBackgroundColor(0x66000000)
            setOnClickListener { hidePicker() }
            addView(sheet, LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dpi(12f), 0, dpi(12f), dpi(18f)) })
        }
        picker = shade
        addView(shade, LayoutParams(-1, -1))
        sheet.translationY = dp(400f)
        sheet.animate().translationY(0f).setDuration(320).setInterpolator(com.mirai.dynamicdot.dot.Spring()).start()
    }

    private fun hidePicker(): Boolean {
        val p = picker ?: return false
        removeView(p); picker = null
        return true
    }

    // ---------------------------------------------------------------- appui long

    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var moved = false

    /**
     * Appui long n'importe où (composant ou vide) : mode édition. Détecté sur l'horodatage
     * des événements, pas sur un minuteur, pour rester fiable même si l'interface rame.
     */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downAt = e.eventTime; downX = e.x; downY = e.y; moved = false }
            MotionEvent.ACTION_MOVE -> if (kotlin.math.hypot(e.x - downX, e.y - downY) > dp(10f)) moved = true
            MotionEvent.ACTION_UP -> if (!editing && picker == null && !moved && e.eventTime - downAt >= 500) {
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel); cancel.recycle()
                setEditing(true)
                return true
            }
        }
        return super.dispatchTouchEvent(e)
    }

    // ---------------------------------------------------------------- panneau

    override fun onProgress(p: Float) {
        // Le centre de contrôle grandit depuis le coin en haut à droite, comme sur iOS
        pivotX = width.toFloat(); pivotY = 0f
        val s = 0.86f + 0.14f * p
        scaleX = s; scaleY = s
        alpha = (p * 1.4f).coerceIn(0f, 1f)
    }

    override fun onBack(): Boolean {
        if (hidePicker()) return true
        if (editing) { setEditing(false); return true }
        return false
    }

    override fun onClosed() {
        removeCallbacks(tick)
        views.values.forEach { it.release() }
    }

    // ---------------------------------------------------------------- grille

    /** Grille de 4 colonnes : chaque composant prend la première place libre (placement dense). */
    private inner class Grid(ctx: Context) : ViewGroup(ctx) {
        private val cols = 4
        private val gap get() = dpi(16f)
        val badges = HashMap<String, View>()
        private var dragging: View? = null
        private var dx = 0f; private var dy = 0f

        private fun cell(width: Int) = (width - gap * (cols - 1)) / cols

        /** Positions (colonne, ligne) de chaque composant, dans l'ordre. */
        private fun place(): Pair<Map<String, IntArray>, Int> {
            val used = ArrayList<BooleanArray>()
            fun free(r: Int, c: Int, w: Int, h: Int): Boolean {
                if (c + w > cols) return false
                for (y in r until r + h) { while (used.size <= y) used += BooleanArray(cols); for (x in c until c + w) if (used[y][x]) return false }
                return true
            }
            val out = LinkedHashMap<String, IntArray>()
            for (id in order) {
                val s = Modules.byId(id) ?: continue
                var r = 0
                search@ while (true) {
                    for (c in 0 until cols) if (free(r, c, s.w, s.h)) {
                        for (y in r until r + s.h) for (x in c until c + s.w) used[y][x] = true
                        out[id] = intArrayOf(c, r, s.w, s.h); break@search
                    }
                    r++
                }
            }
            return out to used.size
        }

        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w = MeasureSpec.getSize(wSpec)
            val c = cell(w)
            val (pos, rows) = place()
            for ((id, p) in pos) {
                val v = views[id] ?: continue
                v.measure(MeasureSpec.makeMeasureSpec(p[2] * c + (p[2] - 1) * gap, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(p[3] * c + (p[3] - 1) * gap, MeasureSpec.EXACTLY))
            }
            badges.values.forEach { it.measure(MeasureSpec.makeMeasureSpec(dpi(26f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dpi(26f), MeasureSpec.EXACTLY)) }
            setMeasuredDimension(w, max(0, rows * c + (rows - 1) * gap))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val c = cell(width)
            val (pos, _) = place()
            for ((id, p) in pos) {
                val v = views[id] ?: continue
                val x = p[0] * (c + gap); val y = p[1] * (c + gap)
                v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
                badges[id]?.let { bdg -> bdg.layout(x - dpi(6f), y - dpi(6f), x - dpi(6f) + bdg.measuredWidth, y - dpi(6f) + bdg.measuredHeight) }
            }
        }

        fun addBadge(id: String) {
            if (id in badges) return
            val b = ImageView(context).apply {
                setImageDrawable(Ico(Ico.Kind.MINUS, Tone.WHITE)); setPadding(dpi(5f), dpi(5f), dpi(5f), dpi(5f))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF6E6E78.toInt()) }
                elevation = dp(4f)
                setOnClickListener { remove(id) }
            }
            badges[id] = b; addView(b)
        }

        fun clearBadges() { badges.values.forEach { removeView(it) }; badges.clear() }

        // Déplacer un composant en mode édition : on le prend, on le lâche sur un autre
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (!editing) return false
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                dragging = views.values.firstOrNull { e.x >= it.left && e.x < it.right && e.y >= it.top && e.y < it.bottom }
                    ?.takeIf { badges.values.none { b -> e.x >= b.left && e.x < b.right && e.y >= b.top && e.y < b.bottom } }
                dx = e.x; dy = e.y
            }
            return e.actionMasked == MotionEvent.ACTION_MOVE && dragging != null
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val v = dragging ?: return editing
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    v.translationX = e.x - dx; v.translationY = e.y - dy; v.elevation = dp(8f)
                    badges[v.tag as String]?.let { it.translationX = v.translationX; it.translationY = v.translationY }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val target = views.values.firstOrNull { it !== v && e.x >= it.left && e.x < it.right && e.y >= it.top && e.y < it.bottom }
                    if (target != null) {
                        order.remove(v.tag as String)
                        order.add(order.indexOf(target.tag as String), v.tag as String)
                        save()
                    }
                    v.translationX = 0f; v.translationY = 0f; v.elevation = 0f
                    badges.values.forEach { it.translationX = 0f; it.translationY = 0f }
                    dragging = null
                    requestLayout()
                }
            }
            return true
        }
    }
}
