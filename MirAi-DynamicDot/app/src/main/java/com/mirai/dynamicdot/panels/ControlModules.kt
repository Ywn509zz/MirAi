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
        ModuleSpec("volume", "Volume", 1, 2, Ico.Kind.SPEAKER) { c, b, s -> SliderModule(c, b, Ico.Kind.SPEAKER, s::volume, s::setVolume) },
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
    ctx: Context, b: PanelBackdrop, kind: Ico.Kind,
    private val get: () -> Float, private val set: (Float) -> Unit,
) : ModuleView(ctx, b, 0f) {
    private var level = 0.5f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
    private val ico = Ico(kind, Tone.WHITE)
    private val icon = ImageView(ctx).apply { setImageDrawable(ico) }
    private val r = RectF()
    init {
        addView(icon, LayoutParams(dpi(26f), dpi(26f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dpi(18f) })
        var y0 = 0f; var l0 = 0f
        setOnTouchListener { _, e ->
            if (editing) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { y0 = e.y; l0 = level; parent.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> { level = (l0 + (y0 - e.y) / height).coerceIn(0f, 1f); set(level); show() }
            }
            true
        }
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); radius = w * 0.42f }
    override fun refresh() { level = get(); show() }
    private fun show() { ico.setColor(if (level > 0.16f) 0xFF3A3A40.toInt() else Tone.WHITE); invalidate() }
    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        // Remplissage blanc depuis le bas, découpé par la forme arrondie de la boîte
        c.save()
        val p = android.graphics.Path().apply { addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, android.graphics.Path.Direction.CW) }
        c.clipPath(p)
        r.set(0f, height * (1f - level), width.toFloat(), height.toFloat())
        c.drawRect(r, fill)
        c.restore()
        drawChild(c, icon, drawingTime)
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
