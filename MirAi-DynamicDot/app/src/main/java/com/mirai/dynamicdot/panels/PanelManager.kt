package com.mirai.dynamicdot.panels

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import com.mirai.dynamicdot.dot.Spring
import com.mirai.dynamicdot.dot.forceHardware
import com.mirai.dynamicdot.dot.log
import com.mirai.dynamicdot.dot.dlog
import de.robv.android.xposed.XposedHelpers
import kotlin.math.abs

/**
 * Centre de notifications et centre de contrôle MirAi, à la place du volet Android.
 * Glisser depuis le haut : à gauche/au centre les notifications, à droite les contrôles.
 */
class PanelManager(
    private val ctx: Context,
    private val wm: WindowManager,
    private val type: Int,
    private val stripHeight: Int,
) {
    enum class Kind { NOTIFICATIONS, CONTROLS }

    private val screen = wm.maximumWindowMetrics.bounds
    private val controls = SystemControls(ctx)
    private var strip: View? = null
    private var gestureMonitor: Any? = null
    private var gestureReceiver: android.view.InputEventReceiver? = null
    private var root: PanelRoot? = null

    companion object {
        /** Doigt posé sur la bande de geste : SystemUI ne doit pas nous voler le geste (pilfer). */
        @Volatile @JvmStatic var touching = false
    }
    private var anim: ValueAnimator? = null
    var enabled = false
        private set

    // ---------------------------------------------------------------- activer / couper

    fun setEnabled(on: Boolean) {
        if (on == enabled) return
        enabled = on
        if (on) addStrip() else { close(immediate = true); removeStrip() }
        stockShade(disabled = on)
        log(if (on) "panneaux MirAi actifs, volet Android coupé" else "panneaux MirAi coupés, volet Android rétabli")
    }

    /** Coupe (ou rétablit) le volet Android : StatusBarManager.disable(DISABLE_EXPAND). */
    private fun stockShade(disabled: Boolean) {
        try {
            val sbm = ctx.getSystemService("statusbar")
            XposedHelpers.callMethod(sbm, "disable", if (disabled) 0x00010000 else 0)
        } catch (t: Throwable) { log("volet Android : impossible de le couper ($t)") }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addStrip() {
        val v = View(ctx)
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f; var downY = 0f; var dragging = false
        var moves = 0; var maxDy = 0f
        var vt: VelocityTracker? = null
        var active = false
        val handle: (MotionEvent) -> Unit = handle@{ e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) active = e.rawY < stripHeight
            if (!active) return@handle
            if (e.actionMasked == MotionEvent.ACTION_MOVE) { moves++; maxDy = maxOf(maxDy, e.rawY - downY) }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    moves = 0; maxDy = 0f
                    dlog("geste: appui x=${e.rawX.toInt()} y=${e.rawY.toInt()} taille=${e.size} outil=${e.getToolType(0)}")
                    downX = e.rawX; downY = e.rawY; dragging = false
                    vt = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dy = e.rawY - downY
                    if (!dragging && dy > slop * 0.6f && dy > abs(e.rawX - downX) * 0.8f) {
                        dragging = true
                        beginDrag(if (downX > screen.width() * 0.66f) Kind.CONTROLS else Kind.NOTIFICATIONS)
                    }
                    if (dragging) dragOpen(dy)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    active = false
                    vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle(); vt = null
                    dlog("geste: fin ${if (e.actionMasked == MotionEvent.ACTION_CANCEL) "ANNULÉ" else "relâché"} mouvements=$moves dyMax=${maxDy.toInt()} dyFinal=${(e.rawY - downY).toInt()} vy=${vy.toInt()} glisse=$dragging")
                    // Geste annulé avant d'avoir été reconnu, mais le doigt est bien descendu
                    val endDy = e.rawY - downY
                    if (!dragging && endDy > slop && endDy > abs(e.rawX - downX) * 0.8f) {
                        dragging = true
                        beginDrag(if (downX > screen.width() * 0.66f) Kind.CONTROLS else Kind.NOTIFICATIONS)
                        dragOpen(endDy)
                    }
                    if (dragging) endDrag(if (e.actionMasked == MotionEvent.ACTION_CANCEL) maxOf(vy, 1200f) else vy)
                    dragging = false
                }
            }
        }
        // Android annule le geste de la bande dès que le doigt en sort : on suit le doigt avec un moniteur de gestes
        // (comme le fait le système), qui reçoit tous les mouvements ; la bande ne sert que de repli.
        var monitorOk = false
        try {
            val im = ctx.getSystemService(android.hardware.input.InputManager::class.java)
            val mon = android.hardware.input.InputManager::class.java.getMethod("monitorGestureInput", String::class.java, Int::class.javaPrimitiveType)
                .invoke(im, "MirAiPanels", 0)
            val ch = mon!!.javaClass.getMethod("getInputChannel").invoke(mon) as android.view.InputChannel
            gestureMonitor = mon
            gestureReceiver = object : android.view.InputEventReceiver(ch, android.os.Looper.getMainLooper()) {
                override fun onInputEvent(event: android.view.InputEvent) {
                    try { if (event is MotionEvent) handle(event) } finally { finishInputEvent(event, true) }
                }
            }
            monitorOk = true
            log("geste: moniteur de gestes actif")
        } catch (t: Throwable) { log("geste: moniteur indisponible, bande seule ($t)") }
        v.setOnTouchListener { _, e -> if (!monitorOk) handle(e); true }
        wm.addView(v, WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, stripHeight, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "MirAiPanelGesture"
        })
        strip = v
        standby()
    }

    private fun stripHeightTo(h: Int) {
        val v = strip ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        if (lp.height == h) return
        lp.height = h
        try { wm.updateViewLayout(v, lp) } catch (_: Throwable) {}
    }

    private fun removeStrip() {
        gestureReceiver?.dispose(); gestureReceiver = null
        try { gestureMonitor?.javaClass?.getMethod("dispose")?.invoke(gestureMonitor) } catch (_: Throwable) {}
        gestureMonitor = null
         strip?.let { try { wm.removeView(it) } catch (_: Throwable) {} }; strip = null }

    // ---------------------------------------------------------------- ouvrir / fermer

    /**
     * Crée la fenêtre du panneau. Pendant un glissement elle ne reçoit pas les touches
     * ([touchable] = false) : une fenêtre qui apparaît sous le doigt fait annuler le geste par
     * Android, et le panneau ne pourrait pas suivre le doigt.
     */
    private fun createRoot(kind: Kind, touchable: Boolean): PanelRoot {
        val nr = PanelRoot(ctx, kind, this)
        root = nr
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        wm.addView(nr, WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type, flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "MirAiPanel"
            forceHardware(this)
        })
        nr.progress = 0f
        nr.backdrop.moving = true
        // Pas de capture d'écran pendant que le doigt suit (test : suspect d'annuler le geste)
        if (touchable) nr.post { nr.backdrop.start(nr, Rect(0, 0, screen.width(), screen.height())) }
        return nr
    }

    private fun setTouchable(on: Boolean) {
        val r = root ?: return
        val lp = r.layoutParams as? WindowManager.LayoutParams ?: return
        val f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val n = if (on) lp.flags and f.inv() else lp.flags or f
        if (n != lp.flags) { lp.flags = n; try { wm.updateViewLayout(r, lp) } catch (_: Throwable) {} }
    }

    /** Ouverture d'un coup (bouton, commande) : le panneau se déroule seul. */
    fun open(kind: Kind) {
        anim?.cancel()
        val r = root
        if (r != null && r.kind == kind) { setTouchable(true); settle(1f); return }
        if (r != null) removeRoot()
        createRoot(kind, touchable = true)
        settle(1f)
    }

    // ---------------------------------------------------------------- suivre le doigt

    /** Début d'un glissement vers le bas : le panneau apparaît fermé, prêt à suivre le doigt. */
    fun beginDrag(kind: Kind) {
        anim?.cancel()
        val r = root
        if (r != null && r.kind != kind) removeRoot()
        if (root == null) createRoot(kind, touchable = false) else { setTouchable(false); root?.backdrop?.moving = true }
    }

    /** Le doigt est descendu de [dy] pixels depuis le bord haut. */
    fun dragOpen(dy: Float) {
        val r = root ?: return
        r.progress = progressFor(r.kind, dy)
    }

    /**
     * Notifications : rideau dont le bord bas suit exactement le doigt (p = dy / hauteur).
     * Contrôles : même idée avec une course plus courte, le panneau n'occupe que le haut.
     */
    private fun progressFor(kind: Kind, dy: Float): Float {
        val travel = if (kind == Kind.NOTIFICATIONS) screen.height() * 1.0f else screen.height() * 0.4f
        return (dy / travel).coerceIn(0f, 1.04f)
    }

    /** Le doigt remonte de [up] pixels depuis le bas du panneau (fermeture au doigt). */
    fun dragClose(up: Float) {
        val r = root ?: return
        // La fenêtre reçoit déjà ce geste : ne pas la rendre intouchable (Android annulerait le geste, le panneau se rouvrirait)
        anim?.cancel(); r.backdrop.moving = true
        val travel = if (r.kind == Kind.NOTIFICATIONS) screen.height() * 1.0f else screen.height() * 0.4f
        r.progress = (1f - up / travel).coerceIn(0f, 1f)
    }

    /** Doigt relâché à la vitesse [vy] (px/s, positif vers le bas) : on termine le mouvement. */
    fun endDrag(vy: Float) {
        val r = root ?: return
        r.post { r.backdrop.start(r, Rect(0, 0, screen.width(), screen.height())) }
        setTouchable(true)
        val p = r.progress
        if (vy < -900f || (p < 0.3f && vy < 900f)) settle(0f) else settle(1f)
    }

    fun close(immediate: Boolean = false) {
        PodsSheet.dismiss()
        if (root == null) return
        if (immediate) { removeRoot(); return }
        settle(0f)
    }

    private fun settle(target: Float) {
        val r = root ?: return
        anim?.cancel()
        r.backdrop.moving = true
        anim = ValueAnimator.ofFloat(r.progress, target).apply {
            duration = if (target > 0f) 420 else 300
            interpolator = if (target > 0f) Spring() else android.view.animation.DecelerateInterpolator()
            addUpdateListener { r.progress = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: Animator) { cancelled = true }
                override fun onAnimationEnd(a: Animator) {
                    if (cancelled) return
                    if (target == 0f) removeRoot() else r.backdrop.moving = false
                }
            })
            start()
        }
    }

    private fun removeRoot() {
        val r = root ?: return
        root = null
        r.release()
        try { wm.removeView(r) } catch (_: Throwable) {}
        standby()
    }

    /**
     * Fenêtre du panneau gardée prête (invisible, intouchable) : en ajouter une pendant que le doigt
     * est posé fait annuler le geste par Android, et le panneau ne suivrait plus le doigt.
     */
    private fun standby() {
        strip?.postDelayed({ if (root == null && strip != null) createRoot(Kind.NOTIFICATIONS, touchable = false) }, 150)
    }

    val system get() = controls
}

/** Fenêtre d'un panneau : fond flouté + contenu. [progress] 0 = fermé, 1 = ouvert. */
@SuppressLint("ViewConstructor")
class PanelRoot(ctx: Context, val kind: PanelManager.Kind, private val pm: PanelManager) : FrameLayout(ctx) {
    val backdrop = PanelBackdrop()
    private val bg = BackdropView(ctx, backdrop, if (kind == PanelManager.Kind.CONTROLS) 0x59000000 else 0x33000000)
    private val content: PanelContent = when (kind) {
        PanelManager.Kind.NOTIFICATIONS -> NotificationCenter(ctx, backdrop, pm)
        PanelManager.Kind.CONTROLS -> ControlCenter(ctx, backdrop, pm)
    }

    /** Hauteur visible du rideau (px) : le flou reste fixe à l'écran, seul son bord bas descend. */
    private var curtainH = 0

    var progress = 0f
        set(v) { field = v; apply(v) }

    /** Flou du système (SurfaceFlinger) : en direct, à chaque image, sans capture. Null si le téléphone ne l'a pas. */
    private var liveBlur: View? = null
    private var liveBlurDrawable: android.graphics.drawable.Drawable? = null
    private val corner = 34f * resources.displayMetrics.density

    init {
        isFocusableInTouchMode = true
        if (kind == PanelManager.Kind.NOTIFICATIONS) {
            // Repli (capture) : le flou est fixe à l'écran, le bord bas arrondi du rideau le dévoile en descendant
            bg.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setRoundRect(0, -corner.toInt(), v.width, minOf(curtainH, v.height).coerceAtLeast(1), corner)
                }
            }
            bg.clipToOutline = true
        }
        addView(bg, LayoutParams(-1, -1))
        addView(content as View, LayoutParams(-1, -1))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow(); requestFocus()
        if (liveBlur == null) setupLiveBlur()
    }

    private fun setupLiveBlur() {
        val wm = context.getSystemService(WindowManager::class.java)
        if (!wm.isCrossWindowBlurEnabled) return
        val d = try {
            val vri = XposedHelpers.callMethod(this, "getViewRootImpl")
            (XposedHelpers.callMethod(vri, "createBackgroundBlurDrawable") as android.graphics.drawable.Drawable).also {
                XposedHelpers.callMethod(it, "setBlurRadius", (48f * resources.displayMetrics.density).toInt())
                XposedHelpers.callMethod(it, "setCornerRadius", corner)
                XposedHelpers.callMethod(it, "setColor", if (kind == PanelManager.Kind.CONTROLS) 0x47000000 else 0x29000000)
            }
        } catch (t: Throwable) { log("panneaux : flou système indisponible ($t)"); return }
        val v = View(context).apply { background = d }
        addView(v, 0, LayoutParams(-1, -1))
        liveBlur = v; liveBlurDrawable = d
        bg.visibility = View.GONE
        backdrop.systemBlur = true
        backdrop.stop()
        log("panneaux : flou système en direct")
        apply(progress)
    }

    private fun apply(p: Float) {
        // Fenêtre gardée prête à progress 0 : rien ne doit se voir
        visibility = if (p <= 0.001f) View.INVISIBLE else View.VISIBLE
        val pc = p.coerceIn(0f, 1f)
        if (kind == PanelManager.Kind.NOTIFICATIONS) {
            // Le flou apparaît là où le volet est déroulé : son bord bas arrondi suit le doigt
            curtainH = (pc * height + (p - 1f).coerceAtLeast(0f) * dp(40f)).toInt()
            liveBlur?.translationY = (curtainH - height).toFloat()
            bg.translationY = 0f
            bg.invalidateOutline()
            bg.alpha = 1f
        } else {
            val a = (pc * 2.5f).coerceIn(0f, 1f)
            bg.alpha = a
            liveBlurDrawable?.alpha = (a * 255).toInt()
        }
        content.onProgress(p)
    }

    // Fermer en tirant vers le haut depuis le bas du panneau, en suivant le doigt
    private var armed = false
    private var closing = false
    private var y0 = 0f
    private var vtc: VelocityTracker? = null

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                armed = e.y > height - dp(130f); closing = false; y0 = e.rawY
                vtc?.recycle(); vtc = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                vtc?.addMovement(e)
                if (armed && !closing && y0 - e.rawY > ViewConfiguration.get(context).scaledTouchSlop) {
                    closing = true
                    val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(c); c.recycle()
                }
                if (closing) { pm.dragClose(y0 - e.rawY); return true }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (closing) {
                vtc?.addMovement(e); vtc?.computeCurrentVelocity(1000)
                val vy = vtc?.yVelocity ?: 0f
                closing = false
                pm.endDrag(vy)
                return true
            }
        }
        return super.dispatchTouchEvent(e)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP && !content.onBack()) pm.close()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    fun release() { content.onClosed(); backdrop.stop() }
}

/** Contenu d'un panneau (centre de notifications, centre de contrôle). */
interface PanelContent {
    /** 0 = fermé, 1 = ouvert ; un peu plus que 1 pendant le rebond. */
    fun onProgress(p: Float)
    /** Retour : true si le contenu l'a géré (fermer une sous-vue). */
    fun onBack(): Boolean = false
    fun onClosed() {}
}
