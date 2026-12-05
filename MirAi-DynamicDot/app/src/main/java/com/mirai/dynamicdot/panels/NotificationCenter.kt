package com.mirai.dynamicdot.panels

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.service.notification.StatusBarNotification
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.mirai.dynamicdot.dot.log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Ouvre une notification depuis SystemUI (autorisé à lancer une activité en arrière-plan). */
fun firePending(ctx: Context, pi: PendingIntent?) {
    if (pi == null) return
    try {
        val o = ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        pi.send(ctx, 0, null, null, null, null, o.toBundle())
    } catch (t: Throwable) { log("ouverture impossible : $t") }
}

/**
 * Centre de notifications, façon iOS 26 : grande heure, cartes en verre empilées par app.
 */
@SuppressLint("ViewConstructor")
class NotificationCenter(ctx: Context, private val backdrop: PanelBackdrop, private val pm: PanelManager) :
    FrameLayout(ctx), PanelContent {

    private val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; clipToPadding = false }
    private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val clock = label(ctx, "", 86f, Tone.WHITE, weight = 200)
    private val date = label(ctx, "", 18f, Tone.SOFT, weight = 600)
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val handle = View(ctx)
    private val expanded = HashSet<String>()
    private val refresh: () -> Unit = { post { rebuild() } }
    private val pad = dpi(14f)

    init {
        clipChildren = false
        val top = resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dpi(28f) }
        col.setPadding(pad, top + dpi(40f), pad, dpi(120f))
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(date.apply { gravity = Gravity.CENTER_HORIZONTAL }, LinearLayout.LayoutParams(-2, -2))
            addView(clock, LinearLayout.LayoutParams(-2, -2).apply { topMargin = -dpi(2f) })
            setOnClickListener { pm.close() }
        }
        col.addView(header, LinearLayout.LayoutParams(-1, -2))
        col.addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(36f) })
        scroll.addView(col, ViewGroup.LayoutParams(-1, -2))
        addView(scroll, LayoutParams(-1, -1))

        // Barre du bas : glisser vers le haut pour refermer
        handle.background = GradientDrawable().apply { cornerRadius = dp(3f); setColor(Tone.SOFT) }
        addView(handle, LayoutParams(dpi(136f), dpi(5f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dpi(12f) })

        tickClock()
        NotificationHub.observe(refresh)
        rebuild()
    }

    private fun tickClock() {
        val now = Date()
        clock.text = SimpleDateFormat("H:mm", Locale.FRANCE).format(now)
        date.text = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(now).replaceFirstChar { it.uppercase() }
        postDelayed({ if (isAttachedToWindow) tickClock() }, 10_000)
    }

    // ---------------------------------------------------------------- contenu

    private fun rebuild() {
        list.removeAllViews()
        val items = NotificationHub.visible()
        if (items.isEmpty()) {
            list.addView(label(context, "Aucune notification", 16f, Tone.FAINT).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, dpi(80f)))
            return
        }
        // Groupes par app, dans l'ordre de la plus récente
        val groups = LinkedHashMap<String, MutableList<StatusBarNotification>>()
        items.forEach { groups.getOrPut(it.packageName) { ArrayList() } += it }
        for ((pkg, g) in groups) {
            if (g.size == 1 || pkg in expanded) {
                if (g.size > 1) list.addView(groupHeader(pkg, g))
                g.forEach { list.addView(swipeable(card(it), it), cardLp()) }
            } else list.addView(stack(pkg, g), cardLp())
        }
        if (items.any { it.isClearable }) {
            val clear = GlassBox(context, backdrop, dp(20f)).apply {
                addView(label(context, "Tout effacer", 15f, Tone.WHITE, weight = 600).apply { gravity = Gravity.CENTER },
                    LayoutParams(-1, -1))
                setOnClickListener { NotificationHub.cancelAll() }
            }
            list.addView(clear, LinearLayout.LayoutParams(dpi(150f), dpi(40f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(14f) })
        }
    }

    private fun cardLp() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10f) }

    private fun appLabel(pkg: String) = try {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (t: Throwable) { pkg }

    private fun appIcon(sbn: StatusBarNotification): Drawable? = try {
        context.packageManager.getApplicationIcon(sbn.packageName)
    } catch (t: Throwable) { sbn.notification.smallIcon?.loadDrawable(context) }

    private fun whenText(sbn: StatusBarNotification): String {
        val age = System.currentTimeMillis() - sbn.postTime
        return when {
            age < 60_000 -> "maintenant"
            age < 3_600_000 -> "il y a ${age / 60_000} min"
            DateUtils.isToday(sbn.postTime) -> SimpleDateFormat("H:mm", Locale.FRANCE).format(Date(sbn.postTime))
            else -> SimpleDateFormat("d MMM", Locale.FRANCE).format(Date(sbn.postTime))
        }
    }

    /** Une carte de notification en verre. */
    private fun card(sbn: StatusBarNotification): GlassBox {
        val n = sbn.notification
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE) ?: ""
        val text = ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT) ?: ""
        val box = GlassBox(context, backdrop, dp(24f))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dpi(14f), dpi(13f), dpi(14f), dpi(14f))
        }
        val icon = ImageView(context).apply {
            setImageDrawable(appIcon(sbn))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, v.width * 0.24f)
            }
            clipToOutline = true
        }
        row.addView(icon, LinearLayout.LayoutParams(dpi(38f), dpi(38f)))
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(label(context, appLabel(sbn.packageName), 13f, Tone.FAINT, weight = 500), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(label(context, whenText(sbn), 13f, Tone.FAINT))
        texts.addView(top)
        if (title.isNotEmpty()) texts.addView(label(context, title, 15.5f, Tone.WHITE, weight = 600), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(3f) })
        if (text.isNotEmpty()) texts.addView(label(context, text, 15f, Tone.SOFT, lines = 4), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(2f) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dpi(12f) })
        box.addView(row)
        box.setOnClickListener {
            firePending(context, n.contentIntent)
            if (n.flags and Notification.FLAG_AUTO_CANCEL != 0) NotificationHub.cancel(sbn.key)
            pm.close()
        }
        return box
    }

    /** Pile repliée : la carte la plus récente, deux bords dessous et le nombre d'autres. */
    private fun stack(pkg: String, g: List<StatusBarNotification>): View {
        val frame = FrameLayout(context).apply { clipChildren = false }
        for (i in 2 downTo 1) {
            if (g.size <= i) continue
            val layer = GlassBox(context, backdrop, dp(22f)).apply { tint = 0x0FFFFFFF }
            frame.addView(layer, LayoutParams(-1, dpi(40f), Gravity.BOTTOM).apply {
                marginStart = dpi(10f * i); marginEnd = dpi(10f * i); bottomMargin = -dpi(8f * i)
            })
        }
        val top = card(g.first())
        top.setOnClickListener { expanded += pkg; rebuild() }
        frame.addView(top, LayoutParams(-1, -2))
        // Pastille « +N » : dans la carte, en bas à droite, bien lisible et jamais coupée
        val more = label(context, "+${g.size - 1}", 12.5f, Tone.WHITE, weight = 700).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(11f); setColor(0x59FFFFFF) }
            setPadding(dpi(9f), dpi(3f), dpi(9f), dpi(3f))
        }
        frame.addView(more, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { bottomMargin = dpi(10f); marginEnd = dpi(12f) })
        return FrameLayout(context).apply { clipChildren = false; setPadding(0, 0, 0, dpi(18f)); addView(frame) }
    }

    private fun groupHeader(pkg: String, g: List<StatusBarNotification>) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dpi(6f), dpi(14f), dpi(2f), 0)
        addView(label(context, appLabel(pkg), 20f, Tone.WHITE, weight = 700), LinearLayout.LayoutParams(0, -2, 1f))
        addView(pill("Réduire") { expanded -= pkg; rebuild() })
        if (g.any { it.isClearable }) addView(pill("Effacer") { g.filter { it.isClearable }.forEach { NotificationHub.cancel(it.key) } },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpi(8f) })
    }

    private fun pill(text: String, onClick: () -> Unit) = GlassBox(context, backdrop, dp(15f)).apply {
        addView(label(context, text, 13f, Tone.WHITE, weight = 600).apply { setPadding(dpi(12f), dpi(6f), dpi(12f), dpi(6f)) })
        setOnClickListener { onClick() }
    }

    /** Glisser une carte de côté pour l'effacer. */
    @SuppressLint("ClickableViewAccessibility")
    private fun swipeable(v: View, sbn: StatusBarNotification): View {
        if (!sbn.isClearable) return v
        return object : FrameLayout(context) {
            private val slop = ViewConfiguration.get(context).scaledTouchSlop
            private var x0 = 0f; private var y0 = 0f; private var dragging = false
            override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; dragging = false }
                    MotionEvent.ACTION_MOVE -> if (abs(e.rawX - x0) > slop && abs(e.rawX - x0) > abs(e.rawY - y0) * 1.5f) {
                        dragging = true; parent.requestDisallowInterceptTouchEvent(true)
                    }
                }
                return dragging
            }
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> { v.translationX = e.rawX - x0; v.alpha = 1f - abs(v.translationX) / width }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (abs(v.translationX) > width * 0.35f) {
                            v.animate().translationX(if (v.translationX > 0) width.toFloat() else -width.toFloat()).alpha(0f)
                                .setDuration(180).withEndAction { NotificationHub.cancel(sbn.key) }.start()
                        } else v.animate().translationX(0f).alpha(1f).setDuration(220).start()
                        dragging = false
                    }
                }
                return true
            }
        }.apply { addView(v) }
    }

    // ---------------------------------------------------------------- panneau

    override fun onProgress(p: Float) {
        // L'heure et les cartes descendent avec le doigt : on voit le contenu dès le début du glissement
        // Le contenu descend avec le fond : même translation, le bord bas suit le doigt
        val pc = p.coerceAtMost(1f)
        translationY = -(1f - pc) * height + (p - 1f).coerceAtLeast(0f) * dp(40f)
        alpha = 1f
    }

    private var flingY = 0f
    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        // Glisser vers le haut depuis la barre du bas, ou en bas de liste : on referme
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> flingY = e.rawY
            MotionEvent.ACTION_UP -> {
                val up = flingY - e.rawY
                val fromHandle = flingY > height - dp(90f)
                if (up > dp(120f) && (fromHandle || !scroll.canScrollVertically(1))) { pm.close(); return true }
            }
        }
        return super.dispatchTouchEvent(e)
    }

    override fun onClosed() { NotificationHub.unobserve(refresh) }
}
