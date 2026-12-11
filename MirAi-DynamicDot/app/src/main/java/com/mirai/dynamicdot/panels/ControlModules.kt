package com.mirai.dynamicdot.panels

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.mirai.dynamicdot.dot.Glyph
import com.mirai.dynamicdot.dot.PodsBridge

/** Un composant du centre de contrôle : identifiant, nom, taille en cases (largeur × hauteur). */
class ModuleSpec(
    val id: String, val name: String, val w: Int, val h: Int, val icon: Ico.Kind,
    val make: (Context, PanelBackdrop, SystemControls) -> ModuleView,
)

/** Vue d'un composant : une boîte de verre qui sait se rafraîchir. */
abstract class ModuleView(ctx: Context, backdrop: PanelBackdrop, radius: Float) : GlassBox(ctx, backdrop, radius) {
    open fun refresh() {}
    open fun release() {}
    /** En mode édition, les composants ne réagissent plus (on les déplace). */
    var editing = false
}

object Modules {
    /** Tous les composants disponibles. Pour en ajouter un : une ligne ici. */
    val all: List<ModuleSpec> = listOf(
        ModuleSpec("connect", "Connexions", 2, 2, Ico.Kind.WIFI) { c, b, s -> ConnectModule(c, b, s) },
        ModuleSpec("media", "Lecteur", 2, 2, Ico.Kind.SPEAKER) { c, b, _ -> MediaModule(c, b) },
        ModuleSpec("brightness", "Luminosité", 1, 2, Ico.Kind.SUN) { c, b, s -> SliderModule(c, b, Ico.Kind.SUN, s::brightness, s::setBrightness) },
        ModuleSpec("volume", "Volume", 1, 2, Ico.Kind.SPEAKER) { c, b, s -> SliderModule(c, b, Ico.Kind.SPEAKER, s::volume, s::setVolume, pods = true) },
        toggle("flashlight", "Lampe", Ico.Kind.FLASHLIGHT, Tone.WHITE, { it.torchOn() }, { s, on -> s.setTorch(on) }),
        toggle("rotation", "Rotation auto", Ico.Kind.ROTATION, Tone.BLUE, { it.rotationOn() }, { s, on -> s.setRotation(on) }),
        toggle("dnd", "Ne pas déranger", Ico.Kind.MOON, Tone.PURPLE, { it.dndOn() }, { s, on -> s.setDnd(on) }),
        toggle("dark", "Mode sombre", Ico.Kind.CONTRAST, Tone.BLUE, { it.darkOn() }, { s, on -> s.setDark(on) }),
        toggle("location", "Localisation", Ico.Kind.LOCATION, Tone.BLUE, { it.locationOn() }, { s, on -> s.setLocation(on) }),
        toggle("saver", "Économie d'énergie", Ico.Kind.BATTERY, Tone.ORANGE, { it.saverOn() }, { s, on -> s.setSaver(on) }),
        action("screenshot", "Capture d'écran", Ico.Kind.SCREENSHOT) { it.screenshot() },
        action("timer", "Minuteur", Ico.Kind.TIMER) { it.openTimer() },
        action("camera", "Appareil photo", Ico.Kind.CAMERA) { it.openCamera() },
        action("calculator", "Calculatrice", Ico.Kind.CALCULATOR) { it.openCalculator() },
        action("settings", "Réglages", Ico.Kind.GEAR) { it.openSettings() },
    )

    val default = listOf("connect", "media", "brightness", "volume", "flashlight", "rotation", "dnd", "screenshot",
        "timer", "camera", "dark", "settings")

    fun byId(id: String) = all.firstOrNull { it.id == id }

    /** Les actions qui ouvrent une app ferment le panneau ; la capture aussi (sinon on capture le panneau). */
    var onLaunch: () -> Unit = {}

    private fun toggle(id: String, name: String, icon: Ico.Kind, color: Int, get: (SystemControls) -> Boolean, set: (SystemControls, Boolean) -> Unit) =
        ModuleSpec(id, name, 1, 1, icon) { c, b, s -> ToggleModule(c, b, icon, color, { get(s) }, { set(s, it) }) }

    private fun action(id: String, name: String, icon: Ico.Kind, run: (SystemControls) -> Unit) =
        ModuleSpec(id, name, 1, 1, icon) { c, b, s -> ActionModule(c, b, icon) { onLaunch(); it.postDelayed({ run(s) }, 350) } }
}

/** Bouton rond qui s'allume (couleur pleine) quand l'option est active. */
@SuppressLint("ViewConstructor")
class ToggleModule(
    ctx: Context, b: PanelBackdrop, kind: Ico.Kind, private val color: Int,
    private val get: () -> Boolean, private val set: (Boolean) -> Unit,
) : ModuleView(ctx, b, 999f) {
    private val ico = Ico(kind, Tone.WHITE)
    private var on = false
    init {
        addView(ImageView(ctx).apply { setImageDrawable(ico); setPadding(dpi(19f), dpi(19f), dpi(19f), dpi(19f)) }, LayoutParams(-1, -1))
        setOnClickListener { if (!editing) { on = !on; show(); set(on); postDelayed({ refresh() }, 600) } }
    }
    override fun refresh() { on = get(); show() }
    private fun show() {
        tint = if (on) (color and 0x00FFFFFF) or 0xE6000000.toInt() else 0x14FFFFFF
        ico.setColor(if (on && color == Tone.WHITE) 0xFF202024.toInt() else Tone.WHITE)
    }
}

/** Bouton rond qui lance une action (ouvrir une app, capture d'écran…). */
@SuppressLint("ViewConstructor")
class ActionModule(ctx: Context, b: PanelBackdrop, kind: Ico.Kind, run: (View) -> Unit) : ModuleView(ctx, b, 999f) {
    init {
        addView(ImageView(ctx).apply { setImageDrawable(Ico(kind, Tone.WHITE)); setPadding(dpi(19f), dpi(19f), dpi(19f), dpi(19f)) }, LayoutParams(-1, -1))
        setOnClickListener { if (!editing) run(this) }
    }
}

/** Grand curseur vertical (luminosité, volume) : on glisse n'importe où dessus. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class SliderModule(
    ctx: Context, private val b: PanelBackdrop, kind: Ico.Kind,
    private val get: () -> Float, private val set: (Float) -> Unit,
    /** Curseur de volume : icône des AirPods quand ils sont connectés, appui long = leurs réglages (comme sur iPhone). */
    private val pods: Boolean = false,
) : ModuleView(ctx, b, 0f) {
    private var level = 0.5f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
    private val ico = Ico(kind, Tone.WHITE)
    private val podsIco = Glyph(Glyph.Kind.HEADPHONES, Tone.WHITE)
    private val icon = ImageView(ctx).apply { setImageDrawable(ico) }
    private val r = RectF()
    private val clip = android.graphics.Path()
    // appelé par le Dot, hors de toute accroche : une exception ici ferait tomber SystemUI
    private val podsListener: () -> Unit = { try { refresh() } catch (_: Throwable) {} }
    private val longPress = Runnable {
        if (PodsBridge.up) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            PodsSheet.show(this, b)
        }
    }
    init {
        addView(icon, LayoutParams(dpi(26f), dpi(26f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dpi(18f) })
        var y0 = 0f; var l0 = 0f; var dragging = false
        val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
        setOnTouchListener { _, e ->
            if (editing) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    y0 = e.y; l0 = level; dragging = false; parent.requestDisallowInterceptTouchEvent(true)
                    if (pods && PodsBridge.up) postDelayed(longPress, 420)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && kotlin.math.abs(e.y - y0) > slop) { dragging = true; removeCallbacks(longPress) }
                    if (dragging) { level = (l0 + (y0 - e.y) / height).coerceIn(0f, 1f); set(level); show() }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
            }
            true
        }
        if (pods) PodsBridge.listeners += podsListener
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); radius = w * 0.42f }
    override fun refresh() { level = get(); show() }
    override fun release() { if (pods) PodsBridge.listeners -= podsListener }
    private fun show() {
        val dark = level > 0.16f
        val withPods = pods && PodsBridge.up
        icon.setImageDrawable(if (withPods) podsIco else ico)
        ico.setColor(if (dark) 0xFF3A3A40.toInt() else Tone.WHITE)
        podsIco.setTint(if (dark) 0xFF3A3A40.toInt() else Tone.WHITE)
        invalidate()
    }
    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        // Remplissage blanc depuis le bas, découpé par la forme arrondie de la boîte
        c.save()
        // chemin gardé d'une image à l'autre (avant : un Path neuf à chaque dessin pendant le glissement)
        clip.reset(); clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, android.graphics.Path.Direction.CW)
        c.clipPath(clip)
        r.set(0f, height * (1f - level), width.toFloat(), height.toFloat())
        c.drawRect(r, fill)
        c.restore()
        drawChild(c, icon, drawingTime)
    }
}

/**
 * Réglages des AirPods ouverts depuis le curseur de volume (appui long), comme sur iPhone :
 * contrôle du bruit (désactivé, réduction du bruit, transparence, adaptatif) et audio spatial.
 * Se pose par-dessus le centre de contrôle ; toucher à côté le referme.
 */
object PodsSheet {
    private var close: (() -> Unit)? = null

    /** Referme la fenêtre (le volet se ferme). */
    fun dismiss() { close?.invoke() }

    fun show(anchor: View, backdrop: PanelBackdrop?) {
        dismiss()
        val root = anchor.rootView as? FrameLayout ?: (anchor.rootView as? android.view.ViewGroup) ?: return
        val ctx = anchor.context
        fun dp(v: Float) = (v * ctx.resources.displayMetrics.density).toInt()
        val scrim = FrameLayout(ctx).apply { setBackgroundColor(0x66000000); alpha = 0f; isClickable = true }
        val card: FrameLayout = if (backdrop != null) GlassBox(ctx, backdrop, dp(30f).toFloat()).apply { tint = 0x30FFFFFF }
        else FrameLayout(ctx).apply {
            // volet One UI : carte sombre arrondie, dans l'esprit de ses fenêtres de détail
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(30f).toFloat(); setColor(0xF2232329.toInt()) }
            elevation = dp(12f).toFloat()
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(18f), dp(20f), dp(20f)) }
        val title = label(ctx, "AirPods", 17f, Tone.WHITE, weight = 600)
        val sub = label(ctx, "", 13f, Tone.FAINT)
        col.addView(title); col.addView(sub)

        col.addView(label(ctx, "Contrôle du bruit", 13f, Tone.FAINT), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18f) })
        val modes = listOf(1 to "Désactivé", 2 to "Réduction\ndu bruit", 3 to "Transparence", 4 to "Adaptatif")
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val dots = HashMap<Int, ImageView>()
        for ((m, name) in modes) {
            val cell = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val ic = ImageView(ctx).apply { setPadding(dp(13f), dp(13f), dp(13f), dp(13f)) }
            dots[m] = ic
            cell.addView(ic, LinearLayout.LayoutParams(dp(54f), dp(54f)))
            cell.addView(label(ctx, name, 11.5f, Tone.SOFT, lines = 2).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6f) })
            cell.setOnClickListener { PodsBridge.setMode(m) }
            row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })

        val spatialRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val spatialIc = ImageView(ctx).apply { setPadding(dp(13f), dp(13f), dp(13f), dp(13f)) }
        spatialRow.addView(spatialIc, LinearLayout.LayoutParams(dp(54f), dp(54f)))
        val spatialTxt = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        spatialTxt.addView(label(ctx, "Audio spatial", 15f, Tone.WHITE, weight = 600))
        val spatialSub = label(ctx, "", 12.5f, Tone.FAINT)
        spatialTxt.addView(spatialSub)
        spatialRow.addView(spatialTxt, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12f) })
        spatialRow.setOnClickListener { PodsBridge.setSpatial(!PodsBridge.spatial) }
        col.addView(spatialRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18f) })
        card.addView(col, FrameLayout.LayoutParams(-1, -2))

        fun circle(on: Boolean) = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(if (on) Tone.WHITE else 0x26FFFFFF)
        }
        fun glyph(m: Int) = when (m) { 2 -> Glyph.Kind.ANC; 3 -> Glyph.Kind.TRANSPARENCY; 4 -> Glyph.Kind.ADAPTIVE; else -> Glyph.Kind.NOISE_OFF }
        val sync = {
            sub.text = if (PodsBridge.battery >= 0) "Batterie ${PodsBridge.battery} %" else "Connectés"
            for ((m, ic) in dots) {
                val on = PodsBridge.mode == m
                ic.background = circle(on)
                ic.setImageDrawable(Glyph(glyph(m), if (on) 0xFF202024.toInt() else Tone.WHITE))
            }
            spatialIc.background = circle(PodsBridge.spatial)
            spatialIc.setImageDrawable(Glyph(Glyph.Kind.HEADPHONES, if (PodsBridge.spatial) 0xFF202024.toInt() else Tone.WHITE))
            spatialSub.text = if (PodsBridge.spatial) "Activé · son en 3D (Dolby)" else "Désactivé"
            if (!PodsBridge.up) scrim.performClick()
        }
        sync()
        // version protégée pour l'écouteur : appelé par le Dot, hors de toute accroche (une exception ferait tomber SystemUI)
        val listener: () -> Unit = { try { sync() } catch (_: Throwable) {} }
        PodsBridge.listeners += listener

        val w = (root.width * 0.9f).toInt().coerceAtMost(dp(420f))
        scrim.addView(card, FrameLayout.LayoutParams(w, -2, Gravity.CENTER))
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        card.scaleX = 0.9f; card.scaleY = 0.9f
        val spring = android.view.animation.PathInterpolator(0.2f, 1.25f, 0.35f, 1f)
        scrim.animate().alpha(1f).setDuration(180).start()
        card.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(spring).start()
        scrim.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { PodsBridge.listeners -= listener; close = null }
        })
        close = { scrim.performClick() }
        scrim.setOnClickListener {
            PodsBridge.listeners -= listener
            close = null
            scrim.setOnClickListener(null)
            card.animate().scaleX(0.92f).scaleY(0.92f).setDuration(160).start()
            scrim.animate().alpha(0f).setDuration(170).withEndAction { root.removeView(scrim) }.start()
        }
        card.isClickable = true // toucher la carte ne la ferme pas
    }
}

/** Connexions : mode avion, données, Wi‑Fi, Bluetooth, en quatre ronds. */
@SuppressLint("ViewConstructor")
class ConnectModule(ctx: Context, b: PanelBackdrop, private val s: SystemControls) : ModuleView(ctx, b, 0f) {
    private class Btn(val ico: Ico, val color: Int, val get: () -> Boolean, val set: (Boolean) -> Unit, val view: View, var on: Boolean = false)
    private val btns = ArrayList<Btn>()
    init {
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        fun row(a: Btn, c: Btn) = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(a.view, LinearLayout.LayoutParams(0, -1, 1f)); addView(c.view, LinearLayout.LayoutParams(0, -1, 1f))
        }
        fun btn(kind: Ico.Kind, color: Int, get: () -> Boolean, set: (Boolean) -> Unit, long: (() -> Unit)? = null): Btn {
            val ico = Ico(kind, Tone.WHITE)
            val circle = object : View(ctx) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(c: Canvas) {
                    val rr = minOf(width, height) * 0.36f
                    val bt = btns.firstOrNull { it.view === this }
                    paint.color = if (bt?.on == true) color else 0x2EFFFFFF
                    c.drawCircle(width / 2f, height / 2f, rr, paint)
                    val i = (rr * 0.62f).toInt()
                    ico.setBounds((width / 2 - i), (height / 2 - i), (width / 2 + i), (height / 2 + i))
                    ico.draw(c)
                }
            }
            val bt = Btn(ico, color, get, set, circle)
            circle.setOnClickListener { if (!editing) { bt.on = !bt.on; circle.invalidate(); set(bt.on); postDelayed({ refresh() }, 1500) } }
            if (long != null) circle.setOnLongClickListener { if (!editing) { Modules.onLaunch(); it.postDelayed({ long() }, 350) }; true }
            btns += bt
            return bt
        }
        val plane = btn(Ico.Kind.PLANE, Tone.ORANGE, s::airplaneOn, s::setAirplane)
        val data = btn(Ico.Kind.DATA, Tone.GREEN, s::dataOn, s::setData)
        val wifi = btn(Ico.Kind.WIFI, Tone.BLUE, s::wifiOn, s::setWifi, s::openWifiSettings)
        val bt = btn(Ico.Kind.BLUETOOTH, Tone.BLUE, s::bluetoothOn, s::setBluetooth, s::openBluetoothSettings)
        grid.addView(row(plane, data), LinearLayout.LayoutParams(-1, 0, 1f))
        grid.addView(row(wifi, bt), LinearLayout.LayoutParams(-1, 0, 1f))
        grid.setPadding(dpi(8f), dpi(8f), dpi(8f), dpi(8f))
        addView(grid, LayoutParams(-1, -1))
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); radius = minOf(w, h) * 0.2f }
    override fun refresh() { btns.forEach { it.on = it.get(); it.view.invalidate() } }
}

/** Lecteur : pochette, titre, artiste, précédent / lecture / suivant. */
@SuppressLint("ViewConstructor")
class MediaModule(ctx: Context, b: PanelBackdrop) : ModuleView(ctx, b, 0f) {
    private val art = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, v.width * 0.18f) }
        clipToOutline = true
        setBackgroundColor(0x33FFFFFF)
    }
    private val title = label(ctx, "Rien en lecture", 15f, Tone.WHITE, weight = 600)
    private val artist = label(ctx, "", 13f, Tone.FAINT)
    private val play = ImageView(ctx)
    private var controller: MediaController? = null
    private val cb = object : MediaController.Callback() {
        override fun onMetadataChanged(m: MediaMetadata?) = refresh()
        override fun onPlaybackStateChanged(s: PlaybackState?) = refresh()
    }

    init {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(14f), dpi(14f), dpi(14f), dpi(10f)) }
        col.addView(art, LinearLayout.LayoutParams(dpi(52f), dpi(52f)))
        col.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10f) })
        col.addView(artist, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(2f) })
        val controls = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun btn(kind: Glyph.Kind, action: (MediaController.TransportControls) -> Unit) = ImageView(ctx).apply {
            setImageDrawable(Glyph(kind, Tone.WHITE)); setPadding(dpi(9f), dpi(9f), dpi(9f), dpi(9f))
            setOnClickListener { if (!editing) controller?.transportControls?.let(action) }
        }
        controls.addView(btn(Glyph.Kind.PREV) { it.skipToPrevious() }, LinearLayout.LayoutParams(0, -1, 1f))
        play.setPadding(dpi(8f), dpi(8f), dpi(8f), dpi(8f))
        play.setOnClickListener { if (!editing) controller?.let { c -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play() } }
        controls.addView(play, LinearLayout.LayoutParams(0, -1, 1f))
        controls.addView(btn(Glyph.Kind.NEXT) { it.skipToNext() }, LinearLayout.LayoutParams(0, -1, 1f))
        col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(controls, LinearLayout.LayoutParams(-1, dpi(40f)))
        addView(col, LayoutParams(-1, -1))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); radius = minOf(w, h) * 0.2f }

    override fun refresh() {
        val c = try {
            context.getSystemService(MediaSessionManager::class.java).getActiveSessions(null)
                .let { l -> l.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: l.firstOrNull() }
        } catch (t: Throwable) { null }
        if (c?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(cb)
            controller = c
            c?.registerCallback(cb, handler)
        }
        val md = c?.metadata
        title.text = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Rien en lecture"
        artist.text = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        val bmp: Bitmap? = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        art.setImageBitmap(bmp)
        val playing = c?.playbackState?.state == PlaybackState.STATE_PLAYING
        play.setImageDrawable(Glyph(if (playing) Glyph.Kind.PAUSE else Glyph.Kind.PLAY, Tone.WHITE))
    }

    override fun release() { controller?.unregisterCallback(cb); controller = null }
}
