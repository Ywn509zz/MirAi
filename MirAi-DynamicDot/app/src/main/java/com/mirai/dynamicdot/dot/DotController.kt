package com.mirai.dynamicdot.dot

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import com.mirai.dynamicdot.glass.BackdropGrabber
import com.mirai.dynamicdot.glass.GlassSettings
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import de.robv.android.xposed.XposedHelpers
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Mesures de l'écran : position de la caméra, barre d'état, tailles de la pilule. */
class Geometry(ctx: Context, wm: WindowManager) {
    private val density = ctx.resources.displayMetrics.density
    fun dp(v: Float) = (v * density).roundToInt()

    private val metrics = wm.maximumWindowMetrics
    private val realW = metrics.bounds.width()
    private val realH = metrics.bounds.height()
    val landscape = realW > realH

    private val statusBarH = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        .let { if (it > 0) ctx.resources.getDimensionPixelSize(it) else dp(24f) }

    /**
     * Côté de la caméra quand le téléphone est en paysage : -1 à gauche, 1 à droite, 0 sinon.
     * Le Dot se pose alors sur la caméra, couché le long du bord (pilule tournée de 90°).
     */
    val side: Int
    /** Largeur « portrait » de référence : le bord le long duquel le Dot s'étend (largeur, ou hauteur en paysage). */
    val screenW: Int

    /**
     * Trou de caméra (A52), en coordonnées « portrait » : x le long du bord, y depuis le bord.
     * Null sur un écran sans encoche (S7). On prend la forme exacte du trou : le rectangle
     * d'encoche fourni par Android descend souvent depuis le bord de l'écran et serait trop grand.
     */
    val cutout: Rect?

    init {
        val dc = if (forceNoCutout()) null else metrics.windowInsets.displayCutout
        fun holeOf(box: Rect): Rect {
            val path = dc?.cutoutPath?.let { p -> RectF().also { p.computeBounds(it, true) } }
            val r = path?.takeIf { !it.isEmpty && RectF(box).contains(it.centerX(), it.centerY()) }
                ?.let { Rect(it.left.toInt(), it.top.toInt(), ceil(it.right).toInt(), ceil(it.bottom).toInt()) } ?: box
            // Le tracé commence souvent par « M 0,0 » (le bord de l'écran) : un trou rond est en fait un carré
            // collé au côté opposé au bord. On garde ce carré.
            return when {
                r.height() > r.width() * 1.15f -> Rect(r.left, r.bottom - r.width(), r.right, r.bottom)
                r.width() > r.height() * 1.15f && box.left == 0 -> Rect(r.right - r.height(), r.top, r.right, r.bottom)
                r.width() > r.height() * 1.15f -> Rect(r.left, r.top, r.left + r.height(), r.bottom)
                else -> r
            }
        }
        val top = dc?.boundingRectTop?.takeIf { !it.isEmpty }
        val left = dc?.boundingRectLeft?.takeIf { !it.isEmpty }
        val right = dc?.boundingRectRight?.takeIf { !it.isEmpty }
        when {
            top != null -> {
                side = 0; screenW = realW
                cutout = holeOf(top).takeIf { abs(it.centerX() - realW / 2) < realW * 0.15f }
            }
            left != null -> {
                // contenu tourné de -90° : le haut « portrait » est le bord gauche, x portrait = H - y
                side = -1; screenW = realH
                val h = holeOf(left)
                cutout = Rect(realH - h.bottom, h.left, realH - h.top, h.right).takeIf { abs(it.centerX() - realH / 2) < realH * 0.15f }
            }
            right != null -> {
                // contenu tourné de +90° : le haut « portrait » est le bord droit, x portrait = y
                side = 1; screenW = realH
                val h = holeOf(right)
                cutout = Rect(h.top, realW - h.right, h.bottom, realW - h.left).takeIf { abs(it.centerX() - realH / 2) < realH * 0.15f }
            }
            else -> { side = 0; screenW = realW; cutout = null }
        }
    }

    val centerX = cutout?.centerX() ?: (screenW / 2)
    val xOffset = centerX - screenW / 2

    /** Au repos, sur un écran à caméra : un disque noir de la taille du trou, caché sous la caméra (mais touchable). */
    /** Au repos, comme sur iOS : une petite pilule toujours visible (autour de la caméra s'il y en a une). */
    val idleH get() = compactH
    val idleW get() = max(dp(96f), (cutout?.width() ?: 0) + dp(56f))

    /** Actif : la pilule épouse la caméra, bord à bord (juste un liseré autour du trou). */
    /** Même épaisseur sur tous les téléphones (≈ celle de l'A52), sauf si la caméra est plus grosse. */
    val compactH = max(dp(33f), (cutout?.height() ?: 0) + dp(4f))
    val compactW = cutout?.let { max(dp(196f), it.width() + dp(150f)) } ?: dp(176f)

    /** Haut de la pilule, en pixels depuis le haut de l'écran. */
    val top = cutout?.let { max(0, it.top - (compactH - it.height()) / 2) } ?: max(dp(2f), (statusBarH - compactH) / 2)

    val expW = min(screenW - dp(20f), dp(372f))

    /** Marge haute du contenu déplié : sous la caméra s'il y en a une. */
    val contentTop = cutout?.let { it.bottom - top + dp(6f) } ?: dp(14f)

    private companion object {
        /** Test : `setprop persist.mirai.dot.nocutout 1` simule un écran sans encoche (S7). */
        fun forceNoCutout(): Boolean = try {
            XposedHelpers.callStaticMethod(
                Class.forName("android.os.SystemProperties"), "getBoolean", "persist.mirai.dot.nocutout", false
            ) as Boolean
        } catch (t: Throwable) { false }
    }
}

/**
 * Le Dynamic Dot. Tourne dans le processus SystemUI : fenêtre système,
 * écoute des notifications, état et rendu.
 */
class DotController(val app: Application) {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var ctx: Context
    private lateinit var wm: WindowManager
    private lateinit var geo: Geometry
    private lateinit var pill: PillView
    /** Racine de la fenêtre : contient la pilule, tournée de 90° quand la caméra est sur le côté (paysage). */
    private lateinit var host: android.widget.FrameLayout
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var display: Display

    // État vivant
    private var media: MediaInfo? = null
    private var mediaKey: String? = null
    private var mediaContent: PendingIntent? = null
    private var mediaController: MediaController? = null
    private var pausedAt = 0L
    private var call: CallInfo? = null
    private var timer: TimerInfo? = null
    private var alert: AlertInfo? = null
    private var charge: ChargeInfo? = null
    private var flash: FlashInfo? = null
    /** Réponse de Sōma en cours d'écriture (done = terminée) et l'ouverture de sa conversation. */
    private data class SomaReply(val text: String, val done: Boolean, val open: PendingIntent?)
    private var somaReply: SomaReply? = null
    private var somaText: TextView? = null
    private var nav: NavInfo? = null
    private var rec: RecInfo? = null
    private var alarm: AlarmInfo? = null
    private var userExpanded = false
    private val seen = HashMap<String, String>()

    // Animations reprises des vidéos MirAi
    private enum class Act { CALL, NAV, REC, TIMER, MEDIA }
    private var focus: Act? = null          // activité choisie en touchant la bulle
    private var currentSec: Act? = null
    private var secEq: EqView? = null
    private var auth: AuthView.Phase? = null
    private var authView: AuthView? = null
    private lateinit var soma: SomaGlow
    private lateinit var panels: com.mirai.dynamicdot.panels.PanelManager
    private val barFit = StatusBarFit()
    private var renderSeq = 0
    private var fullscreen = false

    /** L'app au premier plan demande (ou non) la barre d'état : appelé par l'accroche sur CommandQueue. */
    fun onStatusBarRequested(visible: Boolean) = main.post {
        val full = !visible
        if (full != fullscreen) { fullscreen = full; log("Dot : plein écran=$full"); updateFullscreen() }
    }

    /** En plein écran, le Dot ne reste visible que pour un appel ou une alerte. */
    private fun updateFullscreen() {
        // l'écran verrouillé cache aussi la barre d'état : le Dot y reste (cadenas, Face ID)
        // caméra avant utilisée : One UI noircit le tour de la caméra, le Dot reste par-dessus (avec le point vert)
        // l'accueil One UI cache la barre d'état en paysage : ce n'est pas du plein écran, le Dot reste
        val hide = fullscreen && !locked && !frontCam && foreground != homePkg && mode != Mode.AUTH && mode != Mode.ALERT && mode != Mode.CHARGE && mode != Mode.TORCH && mode != Mode.FLASH && mode != Mode.ALARM && mode != Mode.EXP_CALL_IN && mode != Mode.COMPACT_CALL && mode != Mode.EXP_CALL
        // Appelé à chaque rendu en plein écran : on ne relance le fondu et la mise à jour de la fenêtre que si quelque chose change
        if (hide != shownHide) {
            shownHide = hide
            pill.animate().cancel()
            pill.animate().alpha(if (hide) 0f else 1f).setDuration(if (hide) 150 else 260).start()
        }
        fsHidden = hide
        updateLive()
        val flags = if (hide) lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        if (flags != lp.flags) {
            lp.flags = flags
            if (host.isAttachedToWindow) try { wm.updateViewLayout(host, lp) } catch (_: Throwable) {}
        }
    }

    /** Dernier état demandé au fondu du plein écran (null : jamais appliqué). */
    private var shownHide: Boolean? = null
    /** Pilule masquée par le plein écran (transparente) : rien de ce qu'elle anime n'est visible. */
    private var fsHidden = false
    /** Le contenu du Dot peut être vu : écran allumé et pilule non masquée par le plein écran. */
    private val liveVisible get() = screenOn && !fsHidden
    private var liveShown = true

    /**
     * Égaliseur (et sa capture du son) et échantillonnage du contour : coupés tant que rien n'est visible
     * (écran éteint, plein écran), repris dès que le Dot réapparaît. Rien ne change à l'écran.
     */
    private fun updateLive() {
        if (!::pill.isInitialized) return
        val v = liveVisible
        if (v == liveShown) return
        liveShown = v
        if (v) {
            applyLive()
            updateRimSampler()
        } else {
            eqViews.forEach { if (it.playing) it.playing = false }
            secEq?.let { if (it.playing) it.playing = false }
            rimSampler.stop()
        }
    }

    // Fenêtre de taille fixe : la redimensionner pendant une animation décalait la pilule
    // (réallocation de la surface). La zone tactile, elle, suit la pilule image par image.
    private var regionOk = false
    private var touchRegionOk = false
    private val shape = Rect()
    private val lastTouch = Rect(-1, -1, -1, -1)

    // Ce qui est affiché
    private var mode = Mode.IDLE
    private var signature = ""
    private var playBtn: ImageView? = null
    private val eqViews = ArrayList<EqView>()

    // Verre liquide
    private var glass = GlassSettings()
    private var screenOn = true
    /** Capture du fond pour le verre du Dot : créée seulement si DOT_GLASS l'utilise (son fil ne démarre pas sinon). */
    private val grabber by lazy { BackdropGrabber(onFrame = { bmp, rect -> backdropSet = true; pill.setBackdrop(bmp, rect) }) }
    /** Un fond capturé a été posé sur la pilule (à retirer quand la capture s'arrête). */
    private var backdropSet = false
    private val io = Handler(android.os.HandlerThread("MiraiDotSettings").apply { start() }.looper)

    private fun dp(v: Number) = geo.dp(v.toFloat())

    // ---------------------------------------------------------------- démarrage

    fun start() {
        display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val windowCtx = app.createDisplayContext(display).createWindowContext(WINDOW_TYPE, null)
        ctx = ContextThemeWrapper(windowCtx, android.R.style.Theme_DeviceDefault)
        wm = windowCtx.getSystemService(WindowManager::class.java)
        AudioLevels.context = app
        geo = Geometry(ctx, wm)
        pill = PillView(ctx, geo, this)
        host = object : android.widget.FrameLayout(ctx) {
            // Toucher ailleurs que sur le Dot déplié : Android prévient la racine de la fenêtre, pas la pilule
            override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
                if (e.actionMasked == android.view.MotionEvent.ACTION_OUTSIDE) { onOutsideTouch(); return true }
                return super.dispatchTouchEvent(e)
            }
        }.apply { clipChildren = false }
        host.addView(pill, android.widget.FrameLayout.LayoutParams(-1, -1))

        lp = WindowManager.LayoutParams(
            1, 1, WINDOW_TYPE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "MirAiDynamicDot"
            forceHardware(this)
        }
        pill.snapTo(geo.idleW, geo.idleH, geo.idleH / 2f)
        sizeWindow(geo.idleW.toFloat(), geo.idleH.toFloat(), touchable = false)
        wm.addView(host, lp)
        pill.onShape = { r -> shape.set(r); pushTouchRegion() }
        // Seule la pilule reçoit les touches : la fenêtre, large comme l'écran, laisse passer le reste (volet One UI…)
        host.post { installTouchRegion() }
        pill.visibility = View.VISIBLE

        // SystemUI ne reçoit pas toujours onConfigurationChanged à la rotation : on suit l'écran lui-même
        var lastRotation = display.rotation
        app.getSystemService(DisplayManager::class.java).registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
            override fun onDisplayChanged(id: Int) {
                if (id != Display.DEFAULT_DISPLAY) return
                val r = display.rotation
                if (r != lastRotation) { lastRotation = r; main.postDelayed({ relayout() }, 120) }
            }
        }, main)
        app.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                main.post { relayout() }
            }
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {}
        })

        log("Dot ajouté (encoche : ${geo.cutout}, largeur écran : ${geo.screenW}px)")
        soma = SomaGlow(ctx, wm, WINDOW_TYPE)
        val sbh = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
            .let { if (it > 0) ctx.resources.getDimensionPixelSize(it) else dp(28) }
        panels = com.mirai.dynamicdot.panels.PanelManager(ctx, wm, WINDOW_TYPE, sbh + dp(16))
        registerListener()
        watchTasks()
        watchFrontCamera()
        watchGlassSettings()
        watchScreen()
        watchBattery()
        watchTorch()
        watchRinger()
        watchHeadphones()
        main.postDelayed({ if (screenOn) caseScan(true) }, 3000)
        watchControl()
        // Publié en dernier : si le démarrage échoue en route, les accroches (plein écran, app au premier plan,
        // alertes du système) ne trouvent pas un Dot à moitié construit, qui ferait planter SystemUI.
        instance = this
    }

    // ---------------------------------------------------------------- déverrouillage

    private val authEnd = Runnable { auth = null; render() }

    private fun setAuth(p: AuthView.Phase?, thenMs: Long = 0, next: (() -> Unit)? = null) {
        auth = p
        cancelAuthSteps()
        if (next != null) Runnable { next() }.also { authSteps += it; main.postDelayed(it, scaled(thenMs)) }
        render()
    }
    private val authSteps = ArrayList<Runnable>()

    /** Annule la suite programmée de l'animation de déverrouillage. */
    private fun cancelAuthSteps() {
        main.removeCallbacks(authEnd)
        authSteps.forEach { main.removeCallbacks(it) }
        authSteps.clear()
    }

    /** Visage scanné tant que l'écran verrouillé est affiché (6 s au plus). */
    /** Appelé quand le système lance la reconnaissance faciale (accroche sur FaceManager / Samsung). */
    // Samsung lance la recherche de visage avant même l'annonce « écran allumé » : on ne l'attend pas
    fun onFaceAuth() = main.post {
        if (auth == AuthView.Phase.FAIL || auth == AuthView.Phase.OK) return@post
        // Samsung lance la recherche pendant que l'écran s'allume encore : jouée tout de suite, l'animation
        // d'agrandissement se faisait écran éteint et la pilule « sautait » d'un coup à sa grande taille.
        // On attend que l'écran soit vraiment affiché pour l'agrandir sous les yeux.
        facePending = true
        main.removeCallbacks(pendingFace)
        if (screenOn) main.postDelayed(pendingFace, (250 - (SystemClock.uptimeMillis() - screenOnAt)).coerceAtLeast(0))
        // sinon : lancé par l'événement « écran allumé »
    }
    private var screenOnAt = 0L
    private var facePending = false
    private val pendingFace = Runnable { if (screenOn && facePending) { facePending = false; if (auth == null) authScan() } }

    /** Visage refusé : le Dot secoue la tête, puis reprend la recherche si le système réessaie. */
    fun onFaceFail() = main.postDelayed({ faceFailNow() }, 180)

    private fun faceFailNow() {
        // le code ou l'empreinte vient d'ouvrir le téléphone : Samsung annule la recherche (erreur), ce n'est pas un échec
        val km = app.getSystemService(android.app.KeyguardManager::class.java)
        if (!km.isKeyguardLocked || unlockingAt > SystemClock.uptimeMillis() - 1500) return
        if (auth == null || auth == AuthView.Phase.OK) return
        setAuth(AuthView.Phase.FAIL, 1100) { setAuth(null) }
        pill.shake()
    }

    private var unlockingAt = 0L

    private var frontCam = false

    /** Caméra avant ouverte par une app : petit point vert dans le Dot (comme le témoin d'iOS). */
    private fun watchFrontCamera() {
        try {
            val cm = app.getSystemService(android.hardware.camera2.CameraManager::class.java)
            val fronts = cm.cameraIdList.filter {
                cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
            }.toSet()
            val busy = HashSet<String>()
            cm.registerAvailabilityCallback(object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
                override fun onCameraUnavailable(id: String) { if (id in fronts) { busy += id; update() } }
                override fun onCameraAvailable(id: String) { if (busy.remove(id)) update() }
                private fun update() {
                    val on = busy.isNotEmpty()
                    if (on != frontCam) { frontCam = on; log("Dot : caméra avant ${if (on) "utilisée" else "libre"}"); render(); updateFullscreen() }
                }
            }, main)
        } catch (t: Throwable) { log("caméra avant non suivie : $t") }
    }

    private var lockView: LockView? = null
    private var faceOkAt = 0L

    /** Visage reconnu par le système (accroche) : le déverrouillage qui suit est « par visage ». */
    fun onFaceSuccess() = main.post {
        faceOkAt = SystemClock.uptimeMillis()
        // One UI peut rester sur l'écran verrouillé après le visage (il faut glisser) : on montre la réussite tout de suite
        if (auth != null && auth != AuthView.Phase.OK && auth != AuthView.Phase.LOAD) {
            faceShownAt = faceOkAt
            main.postDelayed({ lockView?.open() }, scaled(380))
            setAuth(AuthView.Phase.LOAD, 380) {
                setAuth(AuthView.Phase.OK, 950) { lockOpened = true; setAuth(null) }
            }
        }
    }
    private var faceShownAt = 0L
    /** Visage reconnu mais écran encore verrouillé (il faut glisser) : le cadenas reste ouvert. */
    private var lockOpened = false

    /** Déverrouillé : animation du visage seulement si c'est lui qui a ouvert ; le cadenas s'ouvre dans tous les cas. */
    private fun onUnlocked() {
        unlockingAt = SystemClock.uptimeMillis()
        val byFace = SystemClock.uptimeMillis() - faceOkAt < 4000
        if (faceShownAt > 0 && SystemClock.uptimeMillis() - faceShownAt < 120_000) {
            // la réussite a déjà été montrée au moment du visage : on déverrouille simplement
            faceShownAt = 0; lockOpened = false; setAuth(null); setLocked(false); return
        }
        if (byFace && auth != null) {
            locked = false // le rendu suivant (chargement, coche) ne cache plus les activités
            main.postDelayed({ lockView?.open() }, scaled(380))
            authSuccess()
        } else {
            // code ou empreinte : pas de coche du visage. Le Dot revient au cadenas puis il s'ouvre.
            val wasScanning = auth != null
            auth = null
            cancelAuthSteps()
            if (wasScanning) render()
            // écran éteint (donc reverrouillé) pendant l'ouverture du cadenas : ce « déverrouillé » tardif est périmé
            val offs = screenOffs
            val unlock = Runnable { if (screenOffs == offs) setLocked(false) }
            main.postDelayed({
                val lv = lockView
                if (lv != null && lv.isAttachedToWindow && mode == Mode.IDLE) lv.open { main.postDelayed(unlock, 150) }
                else unlock.run()
            }, if (wasScanning) 520L else 0L)
        }
    }

    /** Nombre d'extinctions de l'écran : sert à reconnaître une action différée devenue périmée. */
    private var screenOffs = 0

    private var aodView: LockView? = null

    /**
     * Always On Display : le Dot (fenêtre à part) est masqué par le système pendant l'AOD, qui est dessiné
     * dans la fenêtre du volet. On y pose le cadenas, exactement à sa place dans le Dot.
     */
    private fun aodLock(show: Boolean) {
        val root = shadeRoot?.get() as? android.view.ViewGroup
        if (!show || root == null || !locked) { aodView?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }; aodView = null; return }
        if (aodView?.parent === root) return
        val size = dp(19)
        val loc = IntArray(2); root.getLocationOnScreen(loc)
        val right = geo.centerX + geo.idleW / 2 - dp(11)
        val cy = geo.top + geo.compactH / 2
        val v = LockView(ctx)
        val lpA = android.widget.FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START).apply {
            leftMargin = right - size - loc[0]; topMargin = cy - size / 2 - loc[1]
        }
        try { root.addView(v, lpA); v.elevation = 100f; v.bringToFront(); aodView = v } catch (t: Throwable) { log("cadenas AOD impossible : $t") }
    }

    private fun setLocked(l: Boolean) {
        if (l == locked) return
        locked = l
        // Répondre demande un téléphone déverrouillé : on referme le champ (la fenêtre redevient non focalisable,
        // elle ne doit pas prendre le clavier au-dessus de l'écran verrouillé)
        if (l) endReply()
        render()
        if (fullscreen || !l) updateFullscreen()
    }

    private fun authScan() {
        setAuth(AuthView.Phase.SCAN, 6000) { setAuth(null) }
    }

    /** Déverrouillé : chargement bref, coche verte, puis retour au point. */
    private fun authSuccess() {
        setAuth(AuthView.Phase.LOAD, 380) {
            setAuth(AuthView.Phase.OK, 950) { setAuth(null) }
        }
    }

    /** Séquence complète de la vidéo, pour les tests. */
    private fun authDemo() {
        setAuth(AuthView.Phase.SCAN, 1800) { authSuccess() }
    }

    // ---------------------------------------------------------------- commandes (app MirAi, futur Sōma)

    private fun watchControl() {
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                // Une commande qui échoue (fenêtre refusée…) ne doit pas faire tomber SystemUI
                val what = i.getStringExtra("what")
                try { command(what, i) } catch (t: Throwable) { log("commande « $what » impossible : $t") }
            }
        }, android.content.IntentFilter(ACTION_CONTROL), PERMISSION_CONTROL, null, Context.RECEIVER_EXPORTED)
        // Le launcher signale l'accueil (hook/HomeSignal) : Android 13/14 ne le disent pas à SystemUI.
        // Sans permission (le launcher ne l'a pas) ; un envoi d'ailleurs ne peut que remettre le Dot « à l'accueil ».
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                try { onForegroundApp(homePkg) } catch (t: Throwable) { log("accueil : $t") }
            }
        }, android.content.IntentFilter(ACTION_HOME), Context.RECEIVER_EXPORTED)
    }

    private fun command(what: String?, i: android.content.Intent) {
        when (what) {
            "unlock" -> authDemo()
            "charge" -> showCharge(when (i.getStringExtra("kind")) {
                "unplugged" -> ChargeInfo.Kind.UNPLUGGED
                "low" -> ChargeInfo.Kind.LOW
                else -> ChargeInfo.Kind.PLUGGED
            }, i.getIntExtra("level", lastLevel.takeIf { it >= 0 } ?: 50))
            "airpods" -> if (podsUp) { podsOpen = true; bumpPods(); render() } else log("AirPods : canal de contrôle non connecté")
            "airpods_mode" -> podsSetMode(i.getIntExtra("mode", 2))
            "airpods_spatial" -> podsSetSpatial(i.getBooleanExtra("on", true))
            "airpods_state" -> pushPodsState(force = true)
            "airpods_case" -> showCase(CaseInfo(80, 75, 60, false, false, true, connected = podsUp))
            "ble_probe" -> bleProbe()
            "airpods_beacon" -> i.getByteArrayExtra("d")?.let { onBeacon(it, i.getIntExtra("rssi", -100)) }
            "airpods_low" -> showFlash(FlashInfo(FlashInfo.Kind.PODS_LOW, "Batterie faible", i.getIntExtra("level", 20)), 3200)
            "headphones" -> showFlash(FlashInfo(FlashInfo.Kind.HEADPHONES, i.getStringExtra("name") ?: "Écouteurs", i.getIntExtra("level", -1)), 2600)
            "nav" -> {
                nav = if (i.getBooleanExtra("on", true)) NavInfo("test-nav", i.getStringExtra("dist") ?: "200 m", i.getStringExtra("text") ?: "Tourner à droite", null, null) else null
                render()
            }
            "rec" -> {
                rec = if (i.getBooleanExtra("on", true)) RecInfo("test-rec", System.currentTimeMillis(), null, null) else null
                render()
            }
            "soma_reply" -> onSomaReply(
                i.getStringExtra("text").orEmpty(), i.getBooleanExtra("done", false),
                i.getParcelableExtra("open", PendingIntent::class.java), i.getBooleanExtra("clear", false),
            )
            "dump_ui" -> com.mirai.dynamicdot.glass.SystemGlassHooks.dumpAll()
            // diagnostic : ce que le Dot sait à cet instant (tests en VM)
            "dump_dot" -> log("état : mode=$mode premier plan=$foreground accueil=$homePkg verrouillé=$locked écran=$screenOn plein écran=$fullscreen " +
                "activités=${rawActivities()} visibles=${activities()} écartées=$dismissed apps=$actPkg musique=${media?.title}/${media?.playing} minuteur=${timer != null}")
            "open_notifications" -> panels.open(com.mirai.dynamicdot.panels.PanelManager.Kind.NOTIFICATIONS)
            "open_controls" -> panels.open(com.mirai.dynamicdot.panels.PanelManager.Kind.CONTROLS)
            "close_panel" -> panels.close()
            "soma" -> {
                main.removeCallbacks(somaOff)
                if (i.getBooleanExtra("on", true)) {
                    soma.show()
                    val s = i.getIntExtra("seconds", 0)
                    if (s > 0) main.postDelayed(somaOff, scaled(s * 1000L))
                } else soma.hide()
            }
        }
    }

    private val somaOff = Runnable { soma.hide() }

    // ---------------------------------------------------------------- verre liquide

    private fun watchGlassSettings() {
        loadGlass(preview = false)
        try {
            app.contentResolver.registerContentObserver(GlassSettings.URI, false, object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) { loadGlass(preview = true) }
            })
        } catch (t: Throwable) {
            log("réglages du verre non suivis : $t")
        }
    }

    /** Lit les réglages hors du fil principal (l'app peut devoir démarrer). */
    private fun loadGlass(preview: Boolean) = io.post {
        val s = GlassSettings.query(app)
        main.post {
            glass = s
            com.mirai.dynamicdot.glass.SystemGlass.update(s)
            // One UI : on garde les volets Samsung (seulement habillés de verre liquide), pas les panneaux MirAi
            // Les volets d'origine restent (LineageOS et One UI) : ils reçoivent seulement le verre liquide
            val wantPanels = false
            if (wantPanels != panels.enabled) {
                panels.setEnabled(wantPanels)
                // La bande de geste vient d'être posée : on remet le Dot au-dessus d'elle
                if (wantPanels && pill.isAttachedToWindow) { wm.removeViewImmediate(host); wm.addView(host, lp) }
            }
            // Le Dot reste noir : le verre liquide habille le reste de l'interface système
            pill.glass = GlassSettings(enabled = false)
            pill.setFillNow(1f)
            updateCapture()
            log("verre liquide : $s")
        }
    }

    private fun watchScreen() {
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_SCREEN_OFF)
            addAction(android.content.Intent.ACTION_SCREEN_ON)
            addAction(android.content.Intent.ACTION_USER_PRESENT)
        }
        val km = app.getSystemService(android.app.KeyguardManager::class.java)
        // État verrouillé suivi en direct (Android 13+) ; sinon via les événements d'écran ci-dessous
        locked = km.isKeyguardLocked
        try { km.addKeyguardLockedStateListener(app.mainExecutor) { l -> if (l) setLocked(true) } } catch (t: Throwable) { log("verrouillage non suivi en direct : $t") }
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                try { onScreenEvent(i.action, km) } catch (t: Throwable) { log("événement d'écran ${i.action} : $t") }
            }
        }, filter, Context.RECEIVER_EXPORTED)
    }

    /** Cadenas posé dans l'AOD peu après l'extinction (annulé si l'écran se rallume avant). */
    private val aodShow = Runnable { aodLock(true) }

    /** Une étape d'un événement : son erreur est notée, sans arrêter les autres. */
    private inline fun step(what: String, f: () -> Unit) { try { f() } catch (t: Throwable) { log("écran : $what impossible ($t)") } }

    private fun onScreenEvent(action: String?, km: android.app.KeyguardManager) {
        when (action) {
            android.content.Intent.ACTION_SCREEN_ON -> {
                // l'état d'abord, puis chaque étape protégée à part : une étape qui échoue n'empêche pas les suivantes
                screenOn = true
                screenOnAt = SystemClock.uptimeMillis()
                main.removeCallbacks(aodShow)
                if (facePending) { main.removeCallbacks(pendingFace); main.postDelayed(pendingFace, 250) }
                step("cadenas veille") { aodLock(false) }
                step("verrouillage") { setLocked(km.isKeyguardLocked) }
                step("balise boîtier") { caseScan(true) }
                step("égaliseur") { updateLive() }
                // L'animation de visage ne joue que quand le système cherche vraiment un visage (onFaceAuth)
            }
            android.content.Intent.ACTION_SCREEN_OFF -> {
                screenOn = false; screenOffs++
                lockOpened = false; faceShownAt = 0
                main.removeCallbacks(pendingFace); facePending = false
                main.removeCallbacks(aodShow)
                main.postDelayed(aodShow, 900)
                main.postDelayed({ setLocked(km.isKeyguardLocked) }, 700)
                step("contour") { rimSampler.stop() }
                step("visage") { setAuth(null) }
                step("Sōma") { soma.hide() }
                step("panneaux") { panels.close(immediate = true) }
                step("balise boîtier") { caseScan(false) }
                step("égaliseur") { updateLive() }
            }
            android.content.Intent.ACTION_USER_PRESENT -> onUnlocked()
        }
        step("capture") { updateCapture() }
    }

    // ---------------------------------------------------------------- batterie

    private var lastLevel = -1
    private var lastPlugged: Boolean? = null
    private val chargeEnd = Runnable { charge = null; render() }

    /**
     * Chargeur branché ou retiré, batterie qui passe à 20 % : un seul signal, l'état de la batterie
     * (diffusé par le système à chaque changement), comparé au précédent. Le premier ne sert qu'à initialiser.
     */
    private fun watchBattery() {
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                val raw = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
                if (raw < 0) return
                val level = (raw * 100f / scale).roundToInt()
                val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
                val wasPlugged = lastPlugged
                val wasLevel = lastLevel
                lastPlugged = plugged; lastLevel = level
                if (wasPlugged == null) return
                when {
                    plugged != wasPlugged -> showCharge(if (plugged) ChargeInfo.Kind.PLUGGED else ChargeInfo.Kind.UNPLUGGED, level)
                    !plugged && wasLevel > LOW_LEVEL && level <= LOW_LEVEL -> showCharge(ChargeInfo.Kind.LOW, level)
                }
            }
        }, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_EXPORTED)
    }

    private fun showCharge(kind: ChargeInfo.Kind, level: Int) {
        log("Dot : batterie $kind ($level %)")
        charge = ChargeInfo(kind, level.coerceIn(0, 100))
        main.removeCallbacks(chargeEnd)
        main.postDelayed(chargeEnd, scaled(if (kind == ChargeInfo.Kind.LOW) 3200 else 2600))
        render()
    }

    /** Capture le fond seulement quand le verre est réellement visible. */
    // Contour : seulement quand le fond derrière le Dot est presque noir (sinon le noir du Dot se suffit)
    @Volatile private var darkBehind = false
    /** Pixels de la dernière capture du contour (fil io seulement), réutilisés d'une capture à l'autre. */
    private var rimPx = IntArray(0)
    private val rimSampler = BackdropGrabber(scale = 0.08f, frameMs = 1500L, onFrame = { bmp, _ ->
        io.post {
            val dark = try {
                val sw = bmp.copy(Bitmap.Config.ARGB_8888, false)
                val n = sw.width * sw.height
                if (rimPx.size != n) rimPx = IntArray(n)
                sw.getPixels(rimPx, 0, sw.width, 0, 0, sw.width, sw.height)
                sw.recycle()
                var sum = 0.0
                for (c in rimPx) sum += 0.2126 * (c shr 16 and 255) + 0.7152 * (c shr 8 and 255) + 0.0722 * (c and 255)
                n > 0 && sum / n < 34.0
            } catch (t: Throwable) { false } finally {
                // la capture n'est passée qu'ici : on rend son tampon graphique tout de suite plutôt qu'au ramasse-miettes
                bmp.recycle()
            }
            main.post { if (dark != darkBehind) { darkBehind = dark; pill.setRim(rimFor(mode)) } }
        }
    })

    private fun updateRimSampler() {
        if (!::pill.isInitialized) return
        if (mode == Mode.IDLE || !liveVisible || geo.side != 0 || !pill.isAttachedToWindow) { rimSampler.stop(); return }
        val m = dp(14)
        val half = (pill.pw / 2f).toInt() + m
        val r = Rect(geo.centerX - half, 0, geo.centerX + half, geo.top + pill.ph.toInt() + m)
        r.intersect(0, 0, geo.screenW, Int.MAX_VALUE)
        rimSampler.start(pill, r)
    }

    private fun updateCapture() {
        updateRimSampler()
        val needed = DOT_GLASS && glass.enabled && screenOn && pill.visibility == View.VISIBLE &&
            (mode != Mode.IDLE || glass.glassWhenIdle)
        if (!needed || !pill.isAttachedToWindow) {
            if (DOT_GLASS) grabber.stop()
            if (backdropSet) { backdropSet = false; pill.setBackdrop(null, null) }
            return
        }
        // Fenêtre (centrée en haut) + marge pour que le flou ait du contenu sur les bords
        val margin = dp(28)
        val left = geo.screenW / 2 + geo.xOffset - lp.width / 2
        val r = Rect(left - margin, 0, left + lp.width + margin, lp.height + margin)
        r.intersect(0, 0, geo.screenW, Int.MAX_VALUE)
        grabber.start(pill, r)
    }

    // ---------------------------------------------------------------- zone tactile

    private var insetsLogged = false

    /**
     * Déclare à Android que seule la pilule (et sa bulle) reçoit les touches : API interne que
     * SystemUI utilise pour ses propres fenêtres. Si elle manque, on garde l'ancien fonctionnement.
     */
    private fun installTouchRegion() {
        try {
            val iface = Class.forName("android.view.ViewTreeObserver\$OnComputeInternalInsetsListener")
            // Appelé à chaque traversée de la fenêtre (à chaque image quand l'égaliseur tourne) : méthode et champ
            // résolus une seule fois ici, pas à chaque appel
            val infoCls = Class.forName("android.view.ViewTreeObserver\$InternalInsetsInfo")
            val setInsets = XposedHelpers.findMethodExact(infoCls, "setTouchableInsets", Int::class.javaPrimitiveType)
            val regionField = XposedHelpers.findField(infoCls, "touchableRegion")
            val listener = java.lang.reflect.Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { proxy, m, args ->
                when (m.name) {
                    "onComputeInternalInsets" -> {
                        if (!insetsLogged) { insetsLogged = true; log("Dot : zone tactile demandée par Android (${effectiveTouch()})") }
                        val info = args[0]
                        setInsets.invoke(info, 3) // TOUCHABLE_INSETS_REGION
                        (regionField.get(info) as android.graphics.Region).set(effectiveTouch())
                        null
                    }
                    // méthodes d'Object : un null ici (type primitif attendu) lèverait une exception dans la traversée
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    "toString" -> "MirAiDotTouchRegion"
                    else -> null
                }
            }
            XposedHelpers.callMethod(host.viewTreeObserver, "addOnComputeInternalInsetsListener", listener)
            touchRegionOk = true
            if (FIXED_WINDOW) { regionOk = true; relayoutFixedWindow() }
            log("Dot : zone tactile limitée à la pilule")
        } catch (t: Throwable) {
            regionOk = false; touchRegionOk = false
            log("Dot : zone tactile indisponible, fenêtre redimensionnée comme avant ($t)")
        }
    }

    /** Zone qui reçoit les touches : la pilule, sauf au repos (le point ne sert que s'il a une activité écartée). */
    // fil principal seulement ; réutilisés à chaque calcul de la zone tactile
    private val touchF = RectF()
    private val touchR = Rect()

    /** Le Rect rendu est réutilisé au calcul suivant : le copier pour le garder. */
    private fun effectiveTouch(): Rect {
        // La pilule peut être tournée (caméra sur le côté) : on ramène sa forme dans les coordonnées de la fenêtre
        touchF.set(shape)
        pill.matrix.mapRect(touchF)
        touchF.offset(pill.left.toFloat(), pill.top.toFloat())
        touchR.set(touchF.left.toInt(), touchF.top.toInt(), ceil(touchF.right).toInt(), ceil(touchF.bottom).toInt())
        return touchR
    }

    private fun pushTouchRegion() {
        if (!touchRegionOk) return
        val e = effectiveTouch()
        if (e == lastTouch) return
        lastTouch.set(e)
        pill.requestLayout() // force Android à relire la zone tactile
    }

    private fun relayoutFixedWindow() {
        sizeWindow(0f, 0f, true)
    }

    private fun relayout() {
        refreshGeometry()
        render()
    }

    /**
     * Écran d'accueil en paysage, écran verrouillé en portrait : au réveil, l'écran tourne pendant que la
     * reconnaissance faciale démarre. Le Dot se dessinait alors avec les mesures d'avant (coupé, décalé)
     * jusqu'au recalcul. On compare donc à l'orientation réelle de l'écran avant chaque rendu.
     */
    private fun displayLandscape(): Boolean {
        val p = android.graphics.Point()
        @Suppress("DEPRECATION") display.getRealSize(p)
        return p.x > p.y
    }
    private var geoRetries = 0
    private fun checkGeometry() {
        if (geo.landscape == displayLandscape()) { geoRetries = 0; return }
        refreshGeometry()
        // les mesures de la fenêtre arrivent parfois un peu après l'écran : on réessaie brièvement
        if (geo.landscape != displayLandscape() && geoRetries++ < 10) main.postDelayed({ relayout() }, 60)
    }

    private fun refreshGeometry() {
        geo = Geometry(ctx, wm)
        log("Dot : orientation ${if (geo.landscape) "paysage" else "portrait"}, caméra côté ${geo.side}, trou ${geo.cutout}, encoche brute ${wm.maximumWindowMetrics.windowInsets.displayCutout}")
        pill.geo = geo
        signature = "" // force la reconstruction
        if (mode == Mode.IDLE) {
            pill.snapTo(geo.idleW, geo.idleH, geo.idleH / 2f)
            sizeWindow(geo.idleW.toFloat(), geo.idleH.toFloat(), false)
        }
    }

    private fun registerListener(attempt: Int = 0) {
        try {
            val l = DotListener(this)
            val user = try {
                XposedHelpers.callStaticMethod(ActivityManager::class.java, "getCurrentUser") as Int
            } catch (t: Throwable) { 0 }
            // API système utilisée par SystemUI elle-même : pas besoin que
            // l'utilisateur autorise l'accès aux notifications.
            XposedHelpers.callMethod(
                l, "registerAsSystemService",
                app, ComponentName(app.packageName, DotListener::class.java.name), user
            )
            log("écoute des notifications active (utilisateur $user)")
        } catch (t: Throwable) {
            log("écoute des notifications impossible (essai $attempt) : $t")
            if (attempt < 5) main.postDelayed({ registerListener(attempt + 1) }, 3000)
        }
    }

    // ---------------------------------------------------------------- notifications

    fun onConnected(l: NotificationListenerService) = main.post {
        try {
            val ranking = l.currentRanking
            com.mirai.dynamicdot.panels.NotificationHub.listener = l
            // une seule lecture : la liste complète (extras, images) traverse le binder à chaque appel
            val active = l.activeNotifications?.toList().orEmpty()
            com.mirai.dynamicdot.panels.NotificationHub.reset(active)
            active.forEach { handle(it, ranking, initial = true) }
        } catch (t: Throwable) {
            log("lecture initiale impossible : $t")
        }
        render()
    }

    fun onPosted(sbn: StatusBarNotification, map: NotificationListenerService.RankingMap?) = main.post {
        com.mirai.dynamicdot.panels.NotificationHub.post(sbn)
        try { handle(sbn, map, initial = false) } catch (t: Throwable) { log("notification ignorée : $t") }
        render()
    }

    fun onRemoved(sbn: StatusBarNotification) = main.post {
        val k = sbn.key
        com.mirai.dynamicdot.panels.NotificationHub.remove(k)
        seen.remove(k)
        if (call?.key == k) call = null
        if (timer?.key == k) timer = null
        if (nav?.key == k) nav = null
        if (rec?.key == k) rec = null
        if (alarm?.key == k) alarm = null
        if (alert?.key == k) alert = null
        if (mediaKey == k) clearMedia()
        render()
    }

    private fun handle(sbn: StatusBarNotification, map: NotificationListenerService.RankingMap?, initial: Boolean) {
        val n = sbn.notification ?: return
        val pkg = sbn.packageName
        if (pkg == "android" || pkg == app.packageName) return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        val token = ex.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
        val isCall = DotPolicy.isCall(n)
        val ongoing = n.flags and Notification.FLAG_ONGOING_EVENT != 0

        when {
            token != null -> onMedia(sbn, token)
            isCall -> onCall(sbn, title)
            DotPolicy.isRinging(sbn) -> onAlarm(sbn, title, text)
            ongoing && isNav(sbn) -> onNav(sbn, title, text)
            ongoing && isRec(sbn, title, text) -> onRec(sbn)
            ongoing && ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) -> onTimer(sbn, title)
            initial -> seen[sbn.key] = title + "\u0000" + text
            else -> maybeAlert(sbn, map, title, text)
        }
    }

    /**
     * Dernières métadonnées connues du contrôleur. Les redemander (c.metadata) recopie toute la pochette
     * à travers le binder et donne un nouveau Bitmap, que le rendu doit ensuite comparer pixel à pixel.
     */
    private var lastMd: MediaMetadata? = null

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { lastMd = metadata; refreshMedia(null, fresh = false) }
        override fun onPlaybackStateChanged(state: PlaybackState?) = refreshMedia(null, fresh = false)
        override fun onSessionDestroyed() { clearMedia(); render() }
    }

    private fun onMedia(sbn: StatusBarNotification, token: MediaSession.Token) {
        if (mediaController?.sessionToken != token) {
            mediaController?.unregisterCallback(mediaCallback)
            mediaController = MediaController(app, token).also { it.registerCallback(mediaCallback, main); actPkg[Act.MEDIA] = it.packageName }
            media = null
        }
        mediaKey = sbn.key
        mediaContent = sbn.notification.contentIntent
        refreshMedia(sbn.notification, renderNow = false)
    }

    /** [fresh] : relire les métadonnées auprès du contrôleur (notification reçue) ; sinon, les dernières reçues. */
    private fun refreshMedia(n: Notification?, renderNow: Boolean = true, fresh: Boolean = true) {
        val c = mediaController ?: return
        val md = if (fresh) c.metadata.also { lastMd = it } else lastMd
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: n?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: media?.title.orEmpty()
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: n?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: media?.artist.orEmpty()
        val art: Bitmap? = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: n?.getLargeIcon()?.loadDrawable(app)?.toBitmapOrNull()
            // l'ancienne pochette seulement pour le même morceau (au changement, le titre arrive avant l'image)
            ?: media?.art?.takeIf { media?.title == title && media?.artist == artist }
        val st = c.playbackState
        val state = st?.state
        val playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
        if (!playing && media?.playing != false) pausedAt = SystemClock.uptimeMillis()
        // lecture lancée ici alors que les AirPods sont sur l'iPhone : on les reprend (passage automatique)
        if (playing && media?.playing == false && podsUp && !pausedByEar) pods?.takeOver()
        media = MediaInfo(
            title, artist, art, playing,
            position = st?.position ?: 0, duration = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0,
            posTime = st?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(), speed = st?.playbackSpeed ?: 1f,
        )
        main.removeCallbacks(mediaFade)
        if (!playing) main.postDelayed(mediaFade, PAUSED_VISIBLE_MS + 50)
        if (renderNow) render()
    }

    private val mediaFade = Runnable { render() }

    private fun clearMedia() {
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = null
        media = null
        mediaKey = null
        mediaContent = null
        lastMd = null
        // ne garde pas la dernière pochette en mémoire (ces deux champs ne servent qu'à comparer)
        accentArt = null
        shownArt = null
    }

    private fun mediaVisible(): Boolean {
        val m = media ?: return false
        if (m.title.isBlank()) return false
        return m.playing || SystemClock.uptimeMillis() - pausedAt < PAUSED_VISIBLE_MS
    }

    private fun onCall(sbn: StatusBarNotification, title: String) {
        val n = sbn.notification
        val ex = n.extras
        val type = ex.getInt("android.callType", 0) // 1 entrant, 2 en cours, 3 filtrage
        val person = ex.getParcelable("android.callPerson", Person::class.java)
        val answer = ex.getParcelable("android.answerIntent", PendingIntent::class.java) ?: findAction(n, ANSWER_WORDS)
        val decline = ex.getParcelable("android.declineIntent", PendingIntent::class.java) ?: findAction(n, DECLINE_WORDS)
        val hangUp = ex.getParcelable("android.hangUpIntent", PendingIntent::class.java) ?: findAction(n, HANG_UP_WORDS)
        val chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        val incoming = type == 1 || (type == 0 && answer != null && !chrono)
        actPkg[Act.CALL] = sbn.packageName
        call = CallInfo(
            key = sbn.key,
            name = person?.name?.toString()?.takeIf { it.isNotBlank() } ?: title.ifBlank { "Appel" },
            incoming = incoming,
            whenMs = n.`when`,
            showTimer = chrono || type == 2,
            answer = answer,
            decline = decline ?: hangUp,
            hangUp = hangUp ?: decline,
            content = n.contentIntent,
        )
        if (!incoming) userExpanded = false
    }

    private fun onAlarm(sbn: StatusBarNotification, title: String, text: String) {
        val n = sbn.notification
        alarm = AlarmInfo(
            key = sbn.key,
            title = title.ifBlank { appLabel(sbn.packageName) },
            text = text,
            content = n.contentIntent,
            actions = twoActions(n),
        )
    }

    /** Les deux premiers boutons de la notification (libellé, action), sans ceux qui sont incomplets. */
    private fun twoActions(n: Notification): List<Pair<String, PendingIntent>> =
        n.actions.orEmpty().take(2).mapNotNull { a ->
            val t = a.title?.toString() ?: return@mapNotNull null
            val pi = a.actionIntent ?: return@mapNotNull null
            t to pi
        }

    private fun isNav(sbn: StatusBarNotification): Boolean =
        sbn.packageName in NAV_APPS && (sbn.notification.category == Notification.CATEGORY_NAVIGATION || sbn.packageName == "com.waze" ||
            sbn.notification.channelId?.contains("nav", ignoreCase = true) == true)

    private fun isRec(sbn: StatusBarNotification, title: String, text: String): Boolean {
        val pkg = sbn.packageName
        val ch = sbn.notification.channelId.orEmpty()
        val words = "$title $text"
        val recorder = pkg.contains("smartcapture") || pkg.contains("screenrecord") || pkg == "com.android.systemui"
        return recorder && (ch.contains("record", true) || words.contains("enregistr", true) || words.contains("record", true))
    }

    private fun onNav(sbn: StatusBarNotification, title: String, text: String) {
        val n = sbn.notification
        actPkg[Act.NAV] = sbn.packageName
        val old = nav?.arrow?.takeIf { nav?.key == sbn.key }
        val fresh = n.getLargeIcon()?.loadDrawable(app)?.toBitmapOrNull(96)
        // Chaque mise à jour apporte un nouvel objet Bitmap : si l'image est la même, on garde l'ancien,
        // sinon la signature change et tout le contenu est reconstruit (et ré-animé) pour rien
        val arrow = if (fresh != null && old != null && fresh !== old && sameImage(fresh, old)) old else fresh ?: old
        val (dist, instr) = if (title.any { it.isDigit() } || text.isBlank()) title to text else text to title
        nav = NavInfo(sbn.key, dist.ifBlank { "Itinéraire" }, instr, arrow, n.contentIntent)
    }

    private fun sameImage(a: Bitmap, b: Bitmap): Boolean = try {
        !a.isRecycled && !b.isRecycled && a.width == b.width && a.height == b.height && a.sameAs(b)
    } catch (_: Throwable) { false }

    private fun onRec(sbn: StatusBarNotification) {
        val n = sbn.notification
        actPkg[Act.REC] = sbn.packageName
        // l'heure de début vient de la notification si elle l'affiche, sinon de sa première apparition
        val start = when {
            rec?.key == sbn.key -> rec!!.whenMs
            n.`when` > 0 && System.currentTimeMillis() - n.`when` < 6 * 3600_000L -> n.`when`
            else -> System.currentTimeMillis()
        }
        if (rec?.key != sbn.key) log("Dot : enregistrement de l'écran (${sbn.packageName})")
        rec = RecInfo(sbn.key, start, n.contentIntent, findAction(n, STOP_WORDS))
    }

    private fun onTimer(sbn: StatusBarNotification, title: String) {
        val n = sbn.notification
        actPkg[Act.TIMER] = sbn.packageName
        timer = TimerInfo(
            key = sbn.key,
            label = title.ifBlank { appLabel(sbn.packageName) },
            whenMs = n.`when`,
            countDown = n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN),
            content = n.contentIntent,
            actions = twoActions(n),
        )
    }

    private fun maybeAlert(
        sbn: StatusBarNotification, map: NotificationListenerService.RankingMap?, title: String, text: String,
    ) {
        val n = sbn.notification
        val sig = title + "\u0000" + text
        val previous = seen.put(sbn.key, sig)
        if (previous == sig) return
        if (previous != null && n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0) return
        val skipFlags = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_GROUP_SUMMARY
        if (n.flags and skipFlags != 0) return
        if (n.category in QUIET_CATEGORIES) return
        if (title.isBlank()) return
        // Seulement les messages des apps de discussion (aperçu + réponse directe) : pas Snapchat, Pinterest…
        if (!DotPolicy.isMessage(n)) return
        if (sbn.key == repliedKey && SystemClock.uptimeMillis() - repliedAt < 8000) return
        if (map != null) {
            val r = NotificationListenerService.Ranking()
            if (map.getRanking(sbn.key, r)) {
                if (r.importance < NotificationManager.IMPORTANCE_DEFAULT) return
                if (!r.matchesInterruptionFilter() || r.isSuspended) return
            }
        }
        val large = n.getLargeIcon()?.loadDrawable(app)
        val icon: Drawable? = large ?: n.smallIcon?.loadDrawable(app)?.mutate()?.also { it.setTint(Color.WHITE) }
        val ra = n.actions.orEmpty().sortedByDescending { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            .firstOrNull { a -> a.remoteInputs.orEmpty().any { it.allowFreeFormInput } }
        if (replying) return // on ne remplace pas un message auquel on est en train de répondre
        alert = AlertInfo(sbn.key, icon, large != null, title, text, n.contentIntent,
            app = appLabel(sbn.packageName), reply = ra?.actionIntent, inputs = ra?.remoteInputs)
        main.removeCallbacks(alertEnd)
        main.postDelayed(alertEnd, scaled(if (ra != null) ALERT_REPLY_MS else ALERT_MS))
    }

    private val alertEnd = Runnable { alert = null; render() }

    // ---------------------------------------------------------------- réponse directe

    private var replying = false
    private var repliedKey: String? = null
    private var repliedAt = 0L

    /** « Répondre » : le bandeau s'agrandit, un champ prend le clavier (la fenêtre du Dot devient focalisable). */
    /** Répondre demande un téléphone déverrouillé (comme les notifications de One UI). */
    private fun canReply() = alert?.reply != null && !locked

    private fun startReply() {
        if (!canReply()) return
        replying = true
        main.removeCallbacks(alertEnd)
        main.postDelayed(alertEnd, 90_000)
        setFocusable(true)
        render()
    }

    private fun endReply() {
        if (!replying) return
        replying = false
        replyField?.let { f -> ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(f.windowToken, 0) }
        replyField = null
        setFocusable(false)
    }

    private fun setFocusable(on: Boolean) {
        val nf = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        lp.flags = if (on) lp.flags and nf.inv() else lp.flags or nf
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or
            (if (on) WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE else 0)
        if (host.isAttachedToWindow) try { wm.updateViewLayout(host, lp) } catch (_: Throwable) {}
    }

    private fun sendReply(textIn: String) {
        val a = alert ?: return
        val msg = textIn.trim()
        val pi = a.reply; val inputs = a.inputs
        if (msg.isEmpty() || pi == null || inputs == null) return
        try {
            val results = android.os.Bundle()
            inputs.filter { it.allowFreeFormInput }.forEach { results.putCharSequence(it.resultKey, msg) }
            val fill = android.content.Intent().addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND)
            android.app.RemoteInput.addResultsToIntent(inputs, fill, results)
            android.app.RemoteInput.setResultsSource(fill, android.app.RemoteInput.SOURCE_FREE_FORM_INPUT)
            pi.send(app, 0, fill)
            log("Dot : réponse envoyée à ${a.app}")
            repliedKey = a.key; repliedAt = SystemClock.uptimeMillis()
            endReply()
            // petit retour : « Envoyé », puis le Dot se referme
            alert = a.copy(title = "Envoyé", text = msg, reply = null, inputs = null)
            main.removeCallbacks(alertEnd); main.postDelayed(alertEnd, scaled(1400))
        } catch (t: Throwable) {
            log("Dot : réponse non envoyée : $t")
            endReply(); alert = null
        }
        render()
    }

    private var replyField: android.widget.EditText? = null

    private fun findAction(n: Notification, words: List<String>): PendingIntent? =
        n.actions?.firstOrNull { a ->
            val t = a.title?.toString()?.lowercase().orEmpty()
            words.any { t.contains(it) }
        }?.actionIntent

    private fun appLabel(pkg: String) = try {
        app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (t: Throwable) { pkg }

    // ---------------------------------------------------------------- gestes

    fun onTap() {
        when {
            // Point au repos avec une activité écartée : on la remet
            mode == Mode.IDLE && hasDismissed() -> dismissed.clear()
            // Toucher une activité : on ouvre l'app correspondante (rester appuyé déplie le Dot)
            mode.compact -> {
                val pi = when (mode) {
                    Mode.COMPACT_MEDIA -> mediaContent
                    Mode.COMPACT_TIMER -> timer?.content
                    Mode.COMPACT_CALL -> call?.content
                    Mode.COMPACT_NAV -> nav?.content
                    else -> null // enregistrement : le Dot se déplie (bouton Arrêter)
                }
                if (pi != null) { launchFromDot(pi); return } else { userExpanded = true; bumpCollapse() }
            }
            mode == Mode.FLASH && flash?.kind in setOf(FlashInfo.Kind.HEADPHONES, FlashInfo.Kind.LISTEN, FlashInfo.Kind.PODS_LOW) && podsUp -> {
                flash = null; podsOpen = true; bumpPods()
            }
            mode == Mode.EXP_PODS -> { podsOpen = false }
            mode == Mode.CASE -> { caseInfo = null }
            mode == Mode.SOMA -> { val pi = somaReply?.open; somaReply = null; if (pi != null) { launchFromDot(pi); return } }
            mode == Mode.ALERT && replying -> {}
            mode == Mode.ALERT -> { alert?.content?.let(::fire); alert = null }
            mode == Mode.ALARM -> alarm?.content?.let(::fire)
            mode == Mode.EXP_CALL_IN -> call?.content?.let(::fire)
            mode == Mode.EXP_MEDIA -> { mediaContent?.let(::fire); userExpanded = false }
            mode == Mode.EXP_TIMER -> { timer?.content?.let(::fire); userExpanded = false }
            mode == Mode.EXP_NAV -> { nav?.content?.let(::fire); userExpanded = false }
            mode == Mode.EXP_REC -> { userExpanded = false }
            mode == Mode.EXP_CALL -> { call?.content?.let(::fire); userExpanded = false }
            else -> return
        }
        render()
    }

    fun onLongPress() {
        if (mode.compact) { userExpanded = true; bumpCollapse(); render() }
        // Dot au repos + AirPods connectés : appui long = panneau AirPods (modes, batterie)
        else if (mode == Mode.IDLE && podsUp) { podsOpen = true; bumpPods(); render() }
    }

    /** Le Dot réagit à l'appui : il gonfle doucement s'il peut se déplier (activité), sinon juste un petit rebond. */
    fun canExpand(): Boolean = mode.compact || (mode == Mode.IDLE && podsUp)

    // Glisser vers le bas sur le Dot : le centre de notifications suit le doigt
    fun panelDragStart(): Boolean {
        if (!panels.enabled) return false
        panels.beginDrag(com.mirai.dynamicdot.panels.PanelManager.Kind.NOTIFICATIONS); return true
    }
    fun panelDragMove(dy: Float) { if (panels.enabled) panels.dragOpen(dy) }
    fun panelDragEnd(vy: Float) { if (panels.enabled) panels.endDrag(vy) }

    // ---------------------------------------------------------------- repli au doigt

    /** Glisser vers le haut sur le Dot déplié : il se replie en suivant le doigt. Faux si rien à suivre. */
    fun collapseDragStart(): Boolean {
        if (!mode.expanded || mode == Mode.EXP_CALL_IN) { onSwipeUp(); return false }
        // forme visée : celle qu'aurait le Dot sans ce qui le tient déplié
        val a = alert; val u = userExpanded; val f = focus; val sr = somaReply; val po = podsOpen; val ci = caseInfo
        clearTransient()
        val m2 = decide()
        alert = a; userExpanded = u; focus = f; somaReply = sr; podsOpen = po; caseInfo = ci
        // Rien à replier (réveil qui sonne) : pas de suivi du doigt. Sinon le contenu s'effaçait sous le doigt
        // et restait effacé au relâcher, le rendu suivant étant identique.
        if (m2 == mode) { onSwipeUp(); return false }
        main.removeCallbacks(collapse)
        dragMode = mode
        val (w2, h2) = sizeOf(m2)
        pill.beginCollapseDrag(w2, h2, radiusOf(m2, h2))
        boostRefresh(1500)
        return true
    }

    /** Mode affiché au début du repli au doigt : sert à voir s'il a changé pendant le geste (bandeau expiré…). */
    private var dragMode: Mode? = null

    fun collapseDragMove(up: Float) {
        // un peu de résistance au début, puis la forme suit franchement
        val p = (up / dp(150)).coerceIn(0f, 1.2f)
        pill.dragCollapse(p)
    }

    fun collapseDragEnd(vy: Float) {
        // Le Dot a changé d'état pendant le geste : la forme tirée au doigt ne correspond plus à rien,
        // on force un rendu complet vers son état réel (revenir à la forme d'avant le geste serait faux)
        val changed = mode != dragMode
        dragMode = null
        if (pill.dragProgress > 0.33f || vy < -700f) {
            clearTransient()
            if (changed) signature = ""
            render() // repart de la forme actuelle : le ressort termine le mouvement
        } else if (changed) {
            signature = ""
            render()
            if (userExpanded) bumpCollapse()
        } else {
            pill.cancelCollapseDrag()
            if (userExpanded) bumpCollapse()
        }
    }

    /** Referme tout ce qui tient le Dot déplié pour un moment (bandeau, Sōma, AirPods, boîtier, activité dépliée). */
    private fun clearTransient() {
        alert = null
        somaReply = null
        podsOpen = false
        caseInfo = null
        userExpanded = false
        focus = null
    }

    // ---------------------------------------------------------------- Sōma : tirer pour ouvrir

    /** Glisser vers le bas sur la réponse de Sōma : le Dot grandit sous le doigt, puis l'app s'ouvre. */
    fun openDragStart(): Boolean {
        if (mode != Mode.SOMA || somaReply?.open == null) return false
        main.removeCallbacks(somaEnd)
        val tw = geo.screenW - dp(20)
        val th = (geo.screenW * 1.25f).toInt()
        // fenêtre agrandie une seule fois (la redimensionner à chaque image ferait sauter la pilule)
        sizeWindow(tw.toFloat(), th * 1.05f, true)
        pill.beginCollapseDrag(tw, th, dp(36).toFloat(), fade = false)
        boostRefresh(2500)
        return true
    }

    fun openDragMove(dy: Float) {
        // la forme suit le doigt, avec un peu de résistance au-delà de la fin
        val p = dy / dp(320)
        pill.dragCollapse(if (p < 1f) p else 1f + (p - 1f) * 0.15f)
    }

    fun openDragEnd(vy: Float) {
        val pi = somaReply?.open
        if (pi != null && (pill.dragProgress > 0.3f || vy > 900f)) {
            somaReply = null
            launchFromDot(pi)
            render()
        } else {
            pill.cancelCollapseDrag()
            main.postDelayed(somaEnd, scaled(6000))
            pill.postDelayed({ if (mode == Mode.SOMA) sizeWindow(pill.pw, pill.ph, true) }, 450)
        }
    }

    private val somaEnd = Runnable { somaReply = null; render() }

    private fun onSomaReply(text: String, done: Boolean, open: PendingIntent?, clear: Boolean) {
        main.removeCallbacks(somaEnd)
        if (clear) { somaReply = null; render(); return }
        val first = somaReply == null
        somaReply = SomaReply(text.trim(), done, open ?: somaReply?.open)
        if (first) log("Dot : Sōma répond")
        // lu tranquillement : ~9 s, plus pour une longue réponse
        main.postDelayed(somaEnd, if (done) scaled((7000L + text.length * 45L).coerceAtMost(20000L)) else 60_000L)
        somaText?.text = somaShown()
        render()
    }

    private fun somaShown(): String = somaReply?.text?.ifEmpty { "Je réfléchis…" }.orEmpty()

    private val somaPaint by lazy { android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 14.5f * ctx.resources.displayMetrics.scaledDensity } }
    private fun somaLineH() = (somaPaint.fontSpacing * 1.1f).toInt()
    // signature et taille la demandent à chaque rendu : on ne remet en page que si le texte ou la largeur change
    private var somaLinesText: String? = null
    private var somaLinesW = 0
    private var somaLinesN = 1

    private fun somaLines(): Int {
        val t = somaShown()
        val w = geo.expW - dp(32)
        if (w <= 0) return 1
        if (t == somaLinesText && w == somaLinesW) return somaLinesN
        val l = android.text.StaticLayout.Builder.obtain(t, 0, t.length, somaPaint, w).setLineSpacing(0f, 1.1f).build()
        somaLinesText = t; somaLinesW = w
        somaLinesN = l.lineCount.coerceIn(1, SOMA_MAX_LINES)
        return somaLinesN
    }

    private fun somaPanel(): View {
        val p = panel().apply { setPadding(dp(16), geo.contentTop, dp(16), dp(8)) }
        val head = row()
        head.addView(View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Palette.LILAC, Palette.ELECTRIC)).apply { shape = GradientDrawable.OVAL }
        }, LinearLayout.LayoutParams(dp(16), dp(16)))
        head.addView(text("Sōma", 13f, Palette.LILAC, bold = true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        head.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(text("Tirer pour ouvrir", 11.5f, 0x73FFFFFF))
        p.addView(head, LinearLayout.LayoutParams(-1, dp(24)))
        val body = TextView(ctx).apply {
            text = somaShown()
            setTextColor(if (somaReply?.text.isNullOrEmpty()) Palette.MUTED else 0xF0FFFFFF.toInt())
            textSize = 14.5f
            setLineSpacing(0f, 1.1f)
            includeFontPadding = false
            maxLines = SOMA_MAX_LINES
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        somaText = body
        p.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        // poignée : invite à tirer vers le bas
        p.addView(View(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0x40FFFFFF) }
        }, LinearLayout.LayoutParams(dp(34), dp(4)).apply { topMargin = dp(8); gravity = Gravity.CENTER_HORIZONTAL })
        return p
    }

    // ---------------------------------------------------------------- fréquence d'affichage

    private val maxRefresh: Float by lazy {
        try { app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).supportedModes.maxOf { it.refreshRate } }
        catch (t: Throwable) { 60f }
    }
    private val refreshOff = Runnable { setRefresh(0f) }

    /** Pendant une animation, demande la fréquence maximale de l'écran (60, 90, 120 Hz…) pour qu'elle reste fluide. */
    fun boostRefresh(ms: Long) {
        if (maxRefresh <= 61f) return
        setRefresh(maxRefresh)
        main.removeCallbacks(refreshOff)
        main.postDelayed(refreshOff, ms)
    }

    private fun setRefresh(hz: Float) {
        if (!::host.isInitialized || !host.isAttachedToWindow || lp.preferredRefreshRate == hz) return
        lp.preferredRefreshRate = hz
        try { wm.updateViewLayout(host, lp) } catch (_: Throwable) {}
    }

    /** Toucher ailleurs que sur le Dot déplié : il se réduit (sauf appel entrant, qui attend une réponse). */
    fun onOutsideTouch() {
        if (!mode.expanded || mode == Mode.EXP_CALL_IN || replying) return
        main.post { clearTransient(); render() }
    }

    /** Glisser sur le côté : écarte le Dot replié (comme sur iOS), ou le replie s'il est déplié. */
    fun onSwipeSide() = onSwipeUp()

    fun onSwipeUp() {
        if (mode == Mode.EXP_CALL_IN) return
        // Dot replié : on le met de côté tant que son activité ne change pas (morceau, minuteur, appel)
        if (mode.compact && !userExpanded) { dismissCurrent(); return }
        clearTransient()
        render()
    }

    /** Toucher la bulle : on déplie l'activité qu'elle représente. */
    fun onSecondaryTap() {
        focus = currentSec ?: return
        userExpanded = true
        bumpCollapse()
        render()
    }

    private val collapse = Runnable { userExpanded = false; focus = null; render() }
    private fun bumpCollapse() {
        main.removeCallbacks(collapse)
        main.postDelayed(collapse, scaled(EXPANDED_MS))
    }

    private val launcher by lazy { LaunchOverlay(ctx, wm, WINDOW_TYPE) }
    private val launchThread by lazy { Handler(android.os.HandlerThread("MiraiLaunch").apply { start() }.looper) }

    /** Ouvre l'app d'une activité : elle « sort » du Dot (forme qui grandit jusqu'à l'écran). */
    private fun launchFromDot(pi: PendingIntent) {
        val loc = IntArray(2); pill.getLocationOnScreen(loc)
        val f = RectF(shape); pill.matrix.mapRect(f); f.offset(loc[0].toFloat(), loc[1].toFloat())
        if (f.isEmpty) { fire(pi); return }
        val icon = try { app.packageManager.getApplicationIcon(pi.creatorPackage ?: "") } catch (_: Throwable) { null }
        // Lancement hors du fil principal : l'appel au système bloquait une image de l'animation.
        // Les options (qui lisent la pilule) sont préparées ici, sur le fil principal ; seul l'envoi part ailleurs.
        launcher.play(f, icon) { val opts = launchOptions(); launchThread.post { send(pi, opts) } }
    }

    private fun fire(pi: PendingIntent) = send(pi, launchOptions())

    /** L'app sort du Dot pour remplir l'écran (comme depuis le Dynamic Island). Fil principal (lit la pilule). */
    private fun launchOptions(): android.os.Bundle? = try {
        val opts = try {
            val sr = Rect(shape).takeIf { !it.isEmpty } ?: Rect(0, 0, pill.width, pill.height)
            ActivityOptions.makeClipRevealAnimation(pill, sr.left, sr.top, sr.width(), sr.height())
        } catch (t: Throwable) { ActivityOptions.makeBasic() }
        if (Build.VERSION.SDK_INT >= 34) {
            opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        opts.toBundle()
    } catch (t: Throwable) {
        log("action impossible : $t")
        null
    }

    private fun send(pi: PendingIntent, opts: android.os.Bundle?) {
        try {
            pi.send(app, 0, null, null, null, null, opts)
        } catch (t: Throwable) {
            log("action impossible : $t")
        }
    }

    // ---------------------------------------------------------------- rendu

    /** Activités mises de côté par un glissement, avec l'état où elles étaient : elles reviennent si cet état change. */
    private val dismissed = HashMap<Act, String>()

    private fun actState(a: Act) = when (a) {
        Act.CALL -> "${call?.key}"
        Act.TIMER -> "${timer?.key}|${timer?.whenMs}"
        Act.NAV -> "${nav?.key}"
        Act.REC -> "${rec?.key}"
        Act.MEDIA -> "${media?.title}|${media?.artist}|${media?.playing}"
    }

    private fun dismissCurrent() {
        val a = primaryAct() ?: return
        dismissed[a] = actState(a)
        userExpanded = false; focus = null
        render()
    }

    private fun rawActivities(): List<Act> = buildList {
        if (call != null && call?.incoming != true) add(Act.CALL)
        if (nav != null) add(Act.NAV)
        if (rec != null) add(Act.REC)
        if (timer != null) add(Act.TIMER)
        if (mediaVisible()) add(Act.MEDIA)
    }

    /**
     * Activités en cours, de la plus importante à la moins importante, sans celles qu'on a écartées,
     * sans celle de l'app ouverte (inutile de la montrer deux fois), et rien quand l'écran est verrouillé.
     */
    private fun activities(): List<Act> =
        if (locked || isCamera(foreground)) emptyList() else rawActivities().filter { dismissed[it] != actState(it) && actPkg[it] != foreground }

    private val actPkg = HashMap<Act, String>()
    @Volatile private var foreground = ""
    private var locked = false
    val isLocked get() = locked

    /** App au premier plan (accroche sur CommandQueue) : son activité quitte le Dot tant qu'elle est ouverte. */
    fun onForegroundApp(pkg: String?) = main.post {
        val p = pkg.orEmpty()
        if (p == foreground) return@post
        val prev = foreground
        if (prev.isNotEmpty() && prev != homePkg) { leftApp = prev; leftAt = System.currentTimeMillis() }
        foreground = p
        if (fullscreen) updateFullscreen()
        publishCloseTarget()
        // on quitte l'app d'une activité en cours : sa fenêtre rentre dans le Dot (avec rebond)
        val act = actPkg.entries.firstOrNull { it.value == prev }?.key
        if (act != null && screenOn && !locked && prev.isNotEmpty() && act in activities() && !isCamera(p)) {
            // Comme sur iOS (vidéo de référence, 1:31) : l'app se referme d'abord (animation du launcher),
            // puis le Dot « reprend » l'activité en gonflant avec un rebond franc.
            returnRender.run()
        } else render()
    }

    /**
     * App au premier plan dès le début de la transition (la barre d'état ne le dit qu'une fois l'animation finie) :
     * écouteur de tâches de SystemUI, comme celui qu'utilise le launcher.
     */
    /** Tâche du dessus, relue une fois la pile stabilisée. */
    private val stackCheck = Runnable {
        // la tâche qui a le focus (l'accueil compris) ; getRunningTasks ne donne jamais l'accueil sur Android 14
        val pkg = try {
            val atm = XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityTaskManager"), "getService")
            val info = XposedHelpers.callMethod(atm, "getFocusedRootTaskInfo")
            (XposedHelpers.getObjectField(info, "topActivity") as? android.content.ComponentName)?.packageName
        } catch (_: Throwable) { null } ?: try {
            app.getSystemService(android.app.ActivityManager::class.java).getRunningTasks(1).firstOrNull()?.topActivity?.packageName
        } catch (_: Throwable) { null } ?: return@Runnable
        if (dlogOn()) dlog("tâches : pile changée, dessus $pkg")
        onForegroundApp(pkg)
    }

    private fun watchTasks() {
        try {
            val l = object : android.app.TaskStackListener() {
                override fun onTaskMovedToFront(taskInfo: android.app.ActivityManager.RunningTaskInfo) {
                    val pkg = taskInfo.topActivity?.packageName ?: taskInfo.baseActivity?.packageName ?: return
                    if (dlogOn()) dlog("tâches : au premier plan $pkg")
                    onForegroundApp(pkg)
                }
                // One UI ne signale pas toujours le retour à l'accueil par onTaskMovedToFront : on relit la tâche du dessus.
                // Relue après la transition : lue tout de suite, Android 13/14 donnent encore l'app qu'on vient de quitter
                // (le Dot revenait alors sur elle juste après l'accueil).
                override fun onTaskStackChanged() {
                    main.removeCallbacks(stackCheck)
                    main.postDelayed(stackCheck, 350)
                }
            }
            val atm = XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityTaskManager"), "getService")
            XposedHelpers.callMethod(atm, "registerTaskStackListener", l)
            log("tâches : suivi des apps au premier plan actif")
        } catch (t: Throwable) { log("tâches : non suivies ($t)") }
    }

    private var lastTarget = ""
    private var leftApp = ""
    private var leftAt = 0L

    /** Pour le launcher : apps dont l'activité est dans le Dot, et la forme qu'elle prendra (cible de fermeture). */
    private fun publishCloseTarget() {
        val pkgs = rawActivities().filter { dismissed[it] != actState(it) }.mapNotNull { actPkg[it] }.distinct()
        val compact = if (geo.side == 0) {
            val w = geo.compactW; val h = geo.compactH
            "${geo.centerX - w / 2},${geo.top},${geo.centerX + w / 2},${geo.top + h}"
        } else ""
        // 3e champ : l'app au premier plan (c'est elle qui se fermera ; le launcher, lui, voit déjà l'accueil)
        // 4e champ : l'app quittée juste avant (si Android a déjà annoncé l'accueil quand le launcher anime)
        val v = if (pkgs.isEmpty() || compact.isEmpty() || locked) "" else
            pkgs.joinToString(",") + ";" + compact + ";" + foreground + ";" + leftApp + "," + leftAt
        if (v == lastTarget) return
        lastTarget = v
        io.post { try { android.provider.Settings.Global.putString(app.contentResolver, com.mirai.dynamicdot.hook.CloseToDot.KEY, v) } catch (t: Throwable) { log("cible du launcher non publiée : $t") } }
    }

    private val returnRender = Runnable { pill.bouncyNext = true; render() }
    private val homePkg: String by lazy {
        try { app.packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName.orEmpty() } catch (_: Throwable) { "" }
    }

    /** Appareil photo au premier plan : pas d'activité dans le Dot (il ne gêne pas la visée). */
    private fun isCamera(pkg: String) = pkg.contains("camera", true) || pkg.contains("aperture", true) || pkg == "org.codeaurora.snapcam"

    /** Il reste une activité écartée : un toucher sur le point la fait revenir. */
    private fun hasDismissed() = !locked && rawActivities().any { dismissed[it] == actState(it) }

    private fun primaryAct(): Act? = activities().let { a -> focus?.takeIf { it in a } ?: a.firstOrNull() }

    private fun secondaryAct(): Act? { val p = primaryAct(); return activities().firstOrNull { it != p } }

    private fun decide(): Mode {
        // écran verrouillé : One UI garde son plein écran d'appel et de réveil, le Dot reste discret
        call?.let { if (it.incoming && !locked) return Mode.EXP_CALL_IN }
        if (alarm != null && !locked) return Mode.ALARM
        if (charge != null) return Mode.CHARGE
        if (torch != null) return Mode.TORCH
        if (caseInfo != null) return Mode.CASE
        if (podsOpen && podsUp && !locked) return Mode.EXP_PODS
        if (flash != null) return Mode.FLASH
        if (somaReply != null && !locked) return Mode.SOMA
        if (auth != null) return Mode.AUTH
        if (alert != null) return Mode.ALERT
        val top = when (primaryAct()) {
            Act.CALL -> Mode.COMPACT_CALL
            Act.TIMER -> Mode.COMPACT_TIMER
            Act.NAV -> Mode.COMPACT_NAV
            Act.REC -> Mode.COMPACT_REC
            Act.MEDIA -> Mode.COMPACT_MEDIA
            null -> null
        }
        if (top == null) { userExpanded = false; focus = null; return Mode.IDLE }
        if (!userExpanded) return top
        return when (top) {
            Mode.COMPACT_CALL -> Mode.EXP_CALL
            Mode.COMPACT_TIMER -> Mode.EXP_TIMER
            Mode.COMPACT_NAV -> Mode.EXP_NAV
            Mode.COMPACT_REC -> Mode.EXP_REC
            else -> Mode.EXP_MEDIA
        }
    }

    private fun signatureOf(m: Mode): String = when (m) {
        Mode.IDLE -> "idle|$locked|$frontCam|$lockOpened"
        Mode.AUTH -> "auth"
        Mode.CHARGE -> "charge|${charge?.kind}|${charge?.level}"
        Mode.TORCH -> "torch|$torch"
        Mode.FLASH -> "flash|$flash"
        Mode.EXP_PODS -> "pods|$podsBattery|${pods?.mode}|${spatialOn()}"
        Mode.CASE -> "case|$caseInfo"
        Mode.SOMA -> "soma|${somaLines()}|${somaReply?.text?.isEmpty()}"
        Mode.COMPACT_NAV, Mode.EXP_NAV -> "$m|${nav?.distance}|${nav?.instruction}|${nav?.arrow?.let { System.identityHashCode(it) }}"
        Mode.COMPACT_REC, Mode.EXP_REC -> "$m|${rec?.key}|${rec?.whenMs}"
        Mode.ALARM -> "alarm|${alarm?.key}|${alarm?.title}|${alarm?.text}"
        Mode.COMPACT_MEDIA -> "$m|${media?.title}|${media?.artist}"
        Mode.EXP_MEDIA -> "$m|${media?.title}|${media?.artist}|$podsUp|$lastPodsMode"
        Mode.COMPACT_TIMER, Mode.EXP_TIMER -> "$m|${timer?.key}|${timer?.whenMs}|${timer?.label}|${timer?.actions?.map { it.first }}"
        Mode.COMPACT_CALL, Mode.EXP_CALL, Mode.EXP_CALL_IN -> "$m|${call?.name}|${call?.whenMs}|${call?.showTimer}"
        Mode.ALERT -> "$m|${alert?.key}|${alert?.title}|${alert?.text}|${canReply()}|$replying"
    }

    private fun sizeOf(m: Mode): Pair<Int, Int> = when (m) {
        // L'anneau noir que One UI dessine autour de la caméra avant est masqué (fenêtre ScreenDecorOverlay) :
        // le Dot n'a plus à grandir pour le couvrir
        Mode.IDLE -> geo.idleW to geo.idleH
        Mode.AUTH -> geo.compactW to geo.compactH
        Mode.COMPACT_MEDIA, Mode.COMPACT_TIMER, Mode.COMPACT_CALL, Mode.COMPACT_REC -> geo.compactW to geo.compactH
        Mode.COMPACT_NAV -> min(geo.compactW + dp(24), geo.expW) to geo.compactH
        Mode.FLASH -> min(geo.compactW + dp(when (flash?.kind) { FlashInfo.Kind.HEADPHONES, FlashInfo.Kind.PODS_LOW -> 64; FlashInfo.Kind.LISTEN -> 120; else -> 84 }), geo.expW) to geo.compactH
        Mode.EXP_PODS -> geo.expW to geo.contentTop + dp(44 + 12 + 62 + 10 + 34 + 6)
        Mode.CASE -> geo.expW to geo.contentTop + dp(24 + 12 + 92 + 12 + (if (caseInfo?.connected == true) 0 else 50) + 8)
        Mode.EXP_NAV -> geo.expW to geo.contentTop + dp(76)
        Mode.SOMA -> geo.expW to geo.contentTop + dp(24 + 6 + 16) + somaLines() * somaLineH() + dp(4)
        Mode.EXP_REC -> geo.expW to geo.contentTop + dp(66)
        Mode.CHARGE -> min(geo.compactW + dp(72), geo.expW) to geo.compactH
        Mode.TORCH -> min(geo.compactW + dp(56), geo.expW) to geo.compactH
        Mode.ALARM -> geo.expW to geo.contentTop + dp(54 + 12 + 44 + 18)
        Mode.ALERT -> geo.expW to geo.contentTop + dp(ALERT_BODY + 16) + when {
            replying -> dp(10 + 46)
            canReply() -> dp(10 + 40)
            else -> 0
        }
        Mode.EXP_MEDIA -> geo.expW to geo.contentTop + dp(158)
        Mode.EXP_TIMER, Mode.EXP_CALL, Mode.EXP_CALL_IN -> geo.expW to geo.contentTop + dp(66)
    }

    private fun radiusOf(m: Mode, h: Int): Float = if (m.expanded) dp(30).toFloat() else h / 2f

    private var shownTrack: String? = null
    private var prevPressedAt = 0L

    private fun render() {
        if (!::pill.isInitialized) return
        // En paysage le Dot reste en haut, centré (la caméra est alors sur le côté) : Geometry s'adapte
        pill.visibility = View.VISIBLE
        checkGeometry()

        val m = decide()
        if (replying && m != Mode.ALERT) endReply()
        val sig = signatureOf(m)
        val same = m == mode && sig == signature

        // Bulle secondaire : une deuxième activité sort du bout de la pilule (vidéo 19h10)
        val sec = if (m.compact) secondaryAct() else null
        if (sec != currentSec) {
            currentSec = sec
            secEq = null
            pill.setSecondary(sec?.let { buildSecondary(it) })
            if (same) sizeWindow(pill.pw + 2f * pill.secondaryExtra(pill.ph), pill.ph, true)
        }
        if (same) { applyLive(); return }

        val tA = SystemClock.uptimeMillis()
        val (w, h) = sizeOf(m)
        val content = build(m, w, h)
        val tB = SystemClock.uptimeMillis()
        // Flou de mouvement quand le Dot se déplie ou se replie (vidéo 19h06)
        val blur = mode.expanded != m.expanded && mode != Mode.IDLE && m != Mode.IDLE
        // Nouveau morceau dans le même affichage : glissement de la pochette et petite pulsation
        val track = media?.let { it.title + "\u0000" + it.artist }
        if (m == mode && (m == Mode.COMPACT_MEDIA || m == Mode.EXP_MEDIA) && shownTrack != null && track != shownTrack) {
            pill.trackShift = if (SystemClock.uptimeMillis() - prevPressedAt < 3000) -1 else 1
            pill.nudge(if (m == Mode.EXP_MEDIA) 0.02f else 0.05f)
        }
        shownTrack = if (m == Mode.COMPACT_MEDIA || m == Mode.EXP_MEDIA) track else null
        mode = m
        signature = sig
        // Sur un écran à caméra, le point caché sous la caméra reste touchable (il rouvre ce qui a été écarté)
        val touchable = true
        val extra = 2f * pill.secondaryExtra(h.toFloat())
        fitStatusBar(m, w, h)
        val tC = SystemClock.uptimeMillis()
        pill.nextTop = geo.top
        val oldW = lp.width; val oldH = lp.height
        sizeWindow(max(pill.pw, w.toFloat()) * 1.12f + extra, max(pill.ph, h.toFloat()) * 1.12f, touchable)
        val resized = lp.width != oldW || lp.height != oldH
        val tD = SystemClock.uptimeMillis()
        // Si la fenêtre vient de changer de taille, on attend que le système ait fini de la redessiner
        // avant de lancer le mouvement : sinon la pilule se décale (à droite) puis se recentre.
        val seq = ++renderSeq
        val start = Runnable {
            if (seq != renderSeq) return@Runnable
            updateCapture()
            pill.nextTop = geo.top
            pill.morph(w, h, radiusOf(m, h), pill.fillFor(m == Mode.IDLE), content, blur) {
                if (mode == m) {
                    // Petit délai : la pilule est arrivée, on laisse la dernière image se poser avant de rétrécir la fenêtre
                    pill.postDelayed({
                        if (mode == m && seq == renderSeq) {
                            sizeWindow(w.toFloat() + 2f * pill.secondaryExtra(h.toFloat()), h.toFloat(), touchable)
                            updateCapture()
                        }
                    }, 60)
                }
            }
            applyLive()
        }
        if (resized) pill.postDelayed(start, 45) else start.run()
        pushTouchRegion()
        publishCloseTarget()
        if (fullscreen) updateFullscreen()
        if (dlogOn()) dlog("chrono: $m vues=${tB - tA} ms, barre d'état=${tC - tB} ms, fenêtre=${tD - tC} ms, redimensionnée=$resized")
    }

    /** Contour : gris discret dès que le Dot est actif, vert quand le déverrouillage a réussi. */
    private fun rimFor(m: Mode): Int = if (m != Mode.IDLE && darkBehind) 0x59B4B8C8 else 0x00B4B8C8

    private fun buildSecondary(a: Act): View = when (a) {
        Act.TIMER -> glyph(Glyph.Kind.TIMER, Palette.ORANGE)
        Act.NAV -> navArrow(nav?.arrow, 2)
        Act.REC -> glyph(Glyph.Kind.REC, Palette.RED)
        Act.CALL -> glyph(Glyph.Kind.PHONE, Palette.GREEN)
        Act.MEDIA -> FrameLayout(ctx).apply {
            // petit égaliseur centré dans la bulle
            addView(EqView(ctx, accent()).also { secEq = it }, FrameLayout.LayoutParams(dp(18), dp(12), Gravity.CENTER))
        }
    }

    /** Icônes de la barre d'état : elles s'écartent du Dot (ou s'effacent s'il est déplié). */
    private fun fitStatusBar(m: Mode, w: Int, h: Int) {
        if (geo.side != 0) { barFit.apply(Int.MAX_VALUE / 4, Int.MIN_VALUE / 4, dp(8), hide = false); return }
        val bubble = if (m.compact) pill.secondaryExtra(h.toFloat()) else 0f
        val left = (geo.centerX - w / 2f).toInt()
        val right = (geo.centerX + w / 2f + bubble).toInt()
        barFit.apply(left, right, dp(8), hide = m.expanded)
    }

    private fun sizeWindow(w: Float, h: Float, touchable: Boolean) {
        if (regionOk) {
            // Taille fixe : assez grande pour le Dot déplié, son rebond et une bulle
            val nw = geo.screenW - 2 * abs(geo.xOffset)
            val nh = geo.top + geo.contentTop + dp(140) + dp(40)
            val f0 = lp.flags
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            val watchF = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            lp.flags = if (mode.expanded && mode != Mode.EXP_CALL_IN) lp.flags or watchF else lp.flags and watchF.inv()
            val changed = lp.width != nw || lp.height != nh || lp.x != geo.xOffset || lp.flags != f0
            lp.width = nw; lp.height = nh; lp.x = geo.xOffset
            if (changed && pill.isAttachedToWindow) try { wm.updateViewLayout(host, lp) } catch (_: Throwable) {}
            pushTouchRegion()
            return
        }
        // Appelée deux fois par rendu : on ne dérange le gestionnaire de fenêtres que si quelque chose change
        val w0 = lp.width; val h0 = lp.height; val x0 = lp.x; val y0 = lp.y; val g0 = lp.gravity; val f0 = lp.flags
        // Largeur fixe (tout l'écran) : seule la hauteur change. Quand la largeur changeait à la fin d'une animation,
        // la fenêtre se recentrait une image avant la pilule, d'où le petit saut de côté puis le recentrage.
        val along = geo.screenW - 2 * abs(geo.xOffset)
        val depth = maxOf(geo.top, if (pill.nextTop >= 0) pill.nextTop else geo.top) + ceil(h).toInt() + dp(8)
        val plp = pill.layoutParams as android.widget.FrameLayout.LayoutParams
        if (geo.side == 0) {
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.width = along; lp.height = depth; lp.x = geo.xOffset; lp.y = 0
            pill.rotation = 0f
            if (plp.width != -1 || plp.height != -1) { plp.width = -1; plp.height = -1; plp.gravity = Gravity.NO_GRAVITY; pill.layoutParams = plp }
        } else {
            // Caméra sur le côté : la fenêtre longe le bord, la pilule (dessinée « portrait ») y est tournée de 90°
            lp.gravity = (if (geo.side < 0) Gravity.LEFT else Gravity.RIGHT) or Gravity.CENTER_VERTICAL
            lp.width = depth; lp.height = along; lp.x = 0; lp.y = if (geo.side < 0) -geo.xOffset else geo.xOffset
            pill.rotation = if (geo.side < 0) -90f else 90f
            if (plp.width != along || plp.height != depth) { plp.width = along; plp.height = depth; plp.gravity = Gravity.CENTER; pill.layoutParams = plp }
        }
        lp.flags = if (touchable && !(fullscreen && pill.alpha < 0.5f)) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val watch = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        lp.flags = if (mode.expanded && mode != Mode.EXP_CALL_IN) lp.flags or watch else lp.flags and watch.inv()
        val changed = lp.width != w0 || lp.height != h0 || lp.x != x0 || lp.y != y0 || lp.gravity != g0 || lp.flags != f0
        if (changed && pill.isAttachedToWindow) try { wm.updateViewLayout(host, lp) } catch (_: Throwable) {}
    }

    /** Ce qui change sans reconstruire : lecture/pause. */
    private fun applyLive() {
        val playing = media?.playing == true
        // icône redessinée seulement quand l'état change (applyLive tourne à chaque rendu sans reconstruction)
        val btn = playBtn
        if (btn != null && playBtnPlaying != playing) {
            playBtnPlaying = playing
            btn.setImageDrawable(Glyph(if (playing) Glyph.Kind.PAUSE else Glyph.Kind.PLAY, Palette.WHITE))
        }
        // égaliseur (et capture du son) arrêté tant que le Dot n'est pas visible ; réaffecté seulement s'il change
        val eqOn = playing && liveVisible
        eqViews.forEach { if (it.playing != eqOn) it.playing = eqOn }
        secEq?.let { if (it.playing != eqOn) it.playing = eqOn }
        auth?.let { authView?.phase = it }
        pill.setRim(rimFor(mode))
        // Pochette arrivée après le titre (ou changée) : fondu sur place, sans rejouer la transition
        val art = media?.art
        val prevArt = shownArt
        if (art !== prevArt && artViews.isNotEmpty() && !(art != null && prevArt != null && !prevArt.isRecycled && art.sameAs(prevArt))) {
            shownArt = art
            val tint = accent()
            eqViews.forEach { e ->
                android.animation.ValueAnimator.ofArgb(e.color, tint).apply { duration = 320; addUpdateListener { e.color = it.animatedValue as Int } }.start()
            }
            artViews.forEach { v ->
                v.animate().cancel()
                v.animate().alpha(0.2f).setDuration(110).withEndAction {
                    if (art != null) v.setImageBitmap(art) else v.setImageDrawable(null)
                    v.animate().alpha(1f).setDuration(220).start()
                }.start()
            }
        }
    }

    private val artViews = ArrayList<ImageView>()
    private var shownArt: Bitmap? = null
    /** État affiché par le bouton lecture actuel (null : pas encore réglé). */
    private var playBtnPlaying: Boolean? = null

    private fun build(m: Mode, w: Int, h: Int): View? {
        artViews.clear()
        playBtn = null
        playBtnPlaying = null
        eqViews.clear()
        authView = null
        somaText = null // ne garde pas le panneau Sōma (et toutes ses vues) une fois remplacé
        return when (m) {
            Mode.IDLE -> if (frontCam && !locked) FrameLayout(ctx).apply {
                addView(View(ctx).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Palette.GREEN) } },
                    FrameLayout.LayoutParams(dp(7), dp(7), Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = dp(14) })
            } else if (locked) FrameLayout(ctx).apply {
                // cadenas à droite de la pilule (au centre, la caméra le cacherait)
                addView(LockView(ctx).also { lockView = it; if (lockOpened) it.setOpen() }, FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = dp(11) })
            } else null
            // visage à gauche, cadenas à droite (il s'ouvrira au déverrouillage)
            Mode.AUTH -> compact(AuthView(ctx).also { authView = it; it.phase = auth ?: AuthView.Phase.SCAN },
                LockView(ctx).also { lockView = it }.apply { minimumWidth = dp(19); minimumHeight = dp(19) })
            Mode.COMPACT_MEDIA -> compact(roundImage(media?.art, null, 6).also { artViews += it; shownArt = media?.art }, eq())
            Mode.COMPACT_TIMER -> compact(
                glyph(Glyph.Kind.TIMER, Palette.ORANGE),
                chrono(timer!!.whenMs, timer!!.countDown, 14f, Palette.ORANGE)
            )
            Mode.COMPACT_CALL -> compact(
                glyph(Glyph.Kind.PHONE, Palette.GREEN),
                if (call!!.showTimer) chrono(call!!.whenMs, false, 14f, Palette.GREEN)
                else text("Appel", 14f, Palette.GREEN, bold = true)
            )
            Mode.COMPACT_NAV -> compact(navArrow(nav?.arrow, 3), text(nav?.distance.orEmpty(), 14f, Palette.WHITE, bold = true))
            Mode.COMPACT_REC -> compact(glyph(Glyph.Kind.REC, Palette.RED), chrono(rec!!.whenMs, false, 14f, Palette.RED))
            Mode.EXP_NAV -> navPanel()
            Mode.EXP_REC -> recPanel()
            Mode.FLASH -> flashPill()
            Mode.EXP_PODS -> podsPanel()
            Mode.CASE -> casePanel()
            Mode.SOMA -> somaPanel()
            Mode.EXP_MEDIA -> mediaPanel()
            Mode.EXP_TIMER -> timerPanel()
            Mode.EXP_CALL_IN -> callPanel(incoming = true)
            Mode.EXP_CALL -> callPanel(incoming = false)
            Mode.ALERT -> alertPanel()
            Mode.CHARGE -> chargePill()
            Mode.TORCH -> torchPill()
            Mode.ALARM -> alarmPanel()
        }
    }

    /** Charge : mot à gauche, pourcentage et pile à droite (la caméra reste au milieu, libre). */
    private fun chargePill(): View {
        val c = charge ?: ChargeInfo(ChargeInfo.Kind.PLUGGED, 0)
        val color = when (c.kind) {
            ChargeInfo.Kind.PLUGGED -> Palette.GREEN
            ChargeInfo.Kind.LOW -> Palette.RED
            ChargeInfo.Kind.UNPLUGGED -> Palette.WHITE
        }
        val label = when (c.kind) {
            ChargeInfo.Kind.PLUGGED -> "En charge"
            ChargeInfo.Kind.LOW -> "Batterie faible"
            ChargeInfo.Kind.UNPLUGGED -> "Sur batterie"
        }
        val f = FrameLayout(ctx)
        f.addView(text(label, 13f, color, bold = true), FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(16) })
        val right = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        right.addLevel(c, if (c.kind == ChargeInfo.Kind.UNPLUGGED) Palette.WHITE else color)
        f.addView(right, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(14) })
        return f
    }

    /** Pourcentage (chiffres à chasse fixe) puis petite pile, à droite d'une pilule. */
    private fun LinearLayout.addLevel(info: ChargeInfo, textColor: Int) {
        addView(text("${info.level} %", 13f, textColor, bold = true).apply { fontFeatureSettings = "tnum" })
        addView(BatteryView(ctx, info), LinearLayout.LayoutParams(dp(27), dp(13)).apply { marginStart = dp(6) })
    }

    private fun torchPill(): View {
        val on = torch == true
        val f = FrameLayout(ctx)
        f.addView(TorchView(ctx, on), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(12) })
        f.addView(text(if (on) "Allumée" else "Éteinte", 13f, if (on) 0xFFFFD60A.toInt() else Palette.MUTED, bold = true),
            FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(16) })
        return f
    }

    /** Écouteurs : icône à gauche, batterie à droite. Sonnerie : cloche à gauche, mode à droite. */
    private fun flashPill(): View {
        val fl = flash ?: FlashInfo(FlashInfo.Kind.RING, "")
        val f = FrameLayout(ctx)
        val (kind, color) = when (fl.kind) {
            FlashInfo.Kind.HEADPHONES -> Glyph.Kind.HEADPHONES to Palette.WHITE
            FlashInfo.Kind.PODS_LOW -> Glyph.Kind.HEADPHONES to Palette.WHITE
            FlashInfo.Kind.RING -> Glyph.Kind.BELL to Palette.WHITE
            FlashInfo.Kind.VIBRATE -> Glyph.Kind.VIBRATE to Palette.ORANGE
            FlashInfo.Kind.SILENT -> Glyph.Kind.BELL_OFF to Palette.RED
            FlashInfo.Kind.LISTEN -> modeGlyph(fl.level) to Palette.WHITE
        }
        val icon = glyph(kind, color)
        f.addView(icon, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(12) })
        if (fl.kind == FlashInfo.Kind.SILENT) {
            // la cloche bascule, comme le bouton silencieux de l'iPhone
            icon.rotation = -18f
            icon.animate().rotation(0f).setDuration(scaled(520)).setInterpolator(Spring(9.0, 0.35)).start()
        }
        val right = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (fl.kind == FlashInfo.Kind.LISTEN) {
            right.addView(text(fl.label, 13f, Palette.WHITE, bold = true))
        } else if (fl.kind == FlashInfo.Kind.PODS_LOW) {
            right.addLevel(ChargeInfo(ChargeInfo.Kind.LOW, fl.level), Palette.RED)
        } else if (fl.kind == FlashInfo.Kind.HEADPHONES && fl.level >= 0) {
            right.addLevel(ChargeInfo(ChargeInfo.Kind.UNPLUGGED, fl.level), Palette.WHITE)
        } else {
            right.addView(text(fl.label, 13f, if (fl.kind == FlashInfo.Kind.HEADPHONES) Palette.GREEN else color, bold = true))
        }
        f.addView(right, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(14) })
        return f
    }

    private fun navArrow(bmp: Bitmap?, pad: Int): View =
        if (bmp != null) ImageView(ctx).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(pad), dp(pad), dp(pad), dp(pad)) }
        else glyph(Glyph.Kind.ARROW, Palette.WHITE)

    private fun navPanel(): View {
        val n = nav!!
        val p = panel()
        val r = row()
        r.add(navArrow(n.arrow, 4).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x334C5BFF) }
        }, dp(50))
        r.add(column(
            text(n.distance, 24f, Palette.WHITE, bold = true),
            text(n.instruction, 13.5f, Palette.MUTED).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        ), weight = 1f, start = dp(14))
        p.addView(r, LinearLayout.LayoutParams(-1, dp(64)))
        return p
    }

    private fun recPanel(): View {
        val rc = rec!!
        val p = panel()
        val r = row()
        r.add(glyph(Glyph.Kind.REC, Palette.RED, bg = 0x33FF453A), dp(42))
        r.add(column(
            text("Enregistrement de l'écran", 13f, Palette.MUTED),
            chrono(rc.whenMs, false, 24f, Palette.RED)
        ), weight = 1f, start = dp(12))
        rc.stop?.let { pi -> r.add(chip("Arrêter") { fire(pi); bumpCollapse() }, start = dp(8)) }
        p.addView(r, LinearLayout.LayoutParams(-1, dp(54)))
        return p
    }

    // ---------------------------------------------------------------- écouteurs, sonnerie

    private val flashEnd = Runnable { flash = null; render() }

    private fun showFlash(f: FlashInfo, ms: Long) {
        log("Dot : ${f.kind} ${f.label} ${if (f.level >= 0) "${f.level} %" else ""}")
        flash = f
        main.removeCallbacks(flashEnd)
        main.postDelayed(flashEnd, scaled(ms))
        render()
        pill.nudge(0.05f)
    }

    private fun watchRinger() {
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                if (isInitialStickyBroadcast) return
                val m = i.getIntExtra(android.media.AudioManager.EXTRA_RINGER_MODE, -1)
                val f = when (m) {
                    android.media.AudioManager.RINGER_MODE_SILENT -> FlashInfo(FlashInfo.Kind.SILENT, "Silencieux")
                    android.media.AudioManager.RINGER_MODE_VIBRATE -> FlashInfo(FlashInfo.Kind.VIBRATE, "Vibreur")
                    android.media.AudioManager.RINGER_MODE_NORMAL -> FlashInfo(FlashInfo.Kind.RING, "Sonnerie")
                    else -> return
                }
                showFlash(f, 1700)
            }
        }, android.content.IntentFilter(android.media.AudioManager.RINGER_MODE_CHANGED_ACTION), Context.RECEIVER_EXPORTED)
    }

    /** Écouteurs Bluetooth : à la connexion, leur nom puis leur batterie dès qu'elle est connue. */
    private var headset: android.bluetooth.BluetoothDevice? = null
    private var headsetAt = 0L

    private fun watchHeadphones() {
        val battery = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        val f = android.content.IntentFilter().apply {
            addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED")
            addAction("android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED")
            addAction(battery)
        }
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                try {
                    val dev = i.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE, android.bluetooth.BluetoothDevice::class.java) ?: return
                    if (i.action == battery) {
                        val lvl = i.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1)
                        // batterie reçue juste après la connexion : on la montre dans la même pilule
                        if (lvl >= 0 && dev == headset && SystemClock.uptimeMillis() - headsetAt < 6000) showFlash(FlashInfo(FlashInfo.Kind.HEADPHONES, nameOf(dev), lvl), 2600)
                        return
                    }
                    val state = i.getIntExtra(android.bluetooth.BluetoothProfile.EXTRA_STATE, -1)
                    if (state == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED && pods?.device == dev) {
                        // close() vide le canal avant que la lecture s'arrête : onLink(false) ne sera pas appelé
                        pods?.close(); podsUp = false; podsBattery = null
                        resetEar()
                        if (mode == Mode.EXP_PODS) { podsOpen = false; render() }
                    }
                    if (state != android.bluetooth.BluetoothProfile.STATE_CONNECTED) return
                    if (AirPodsLink.isAirPods(dev)) main.postDelayed({ podsLink()?.connect(dev) }, 1200)
                    if (dev == headset && SystemClock.uptimeMillis() - headsetAt < 6000) return // A2DP puis casque : une seule fois
                    headset = dev; headsetAt = SystemClock.uptimeMillis()
                    val lvl = try { dev.javaClass.getMethod("getBatteryLevel").invoke(dev) as Int } catch (_: Throwable) { -1 }
                    showFlash(FlashInfo(FlashInfo.Kind.HEADPHONES, if (lvl >= 0) nameOf(dev) else "Connectés", lvl), 2600)
                    if (lvl < 0 && !AirPodsLink.isAirPods(dev)) scanApplePods(dev)
                    else if (lvl < 0) main.postDelayed({ if (podsBattery == null) scanApplePods(dev) }, 2500) // canal AACP absent : balise BLE
                } catch (t: Throwable) { log("écouteurs : $t") }
            }
        }, f, Context.RECEIVER_EXPORTED)
        PodsBridge.setMode = { m -> podsSetMode(m) }
        PodsBridge.setSpatial = { on -> podsSetSpatial(on) }
        // interface système redémarrée alors que les AirPods étaient déjà connectés
        main.postDelayed({ connectedPods()?.let { d -> log("AirPods : déjà connectés, ouverture du canal"); podsLink()?.connect(d) } ?: log("AirPods : aucun connecté au démarrage") }, 2500)
    }

    /** Mode d'écoute demandé (commande, centre de contrôle) : envoyé aux AirPods, puis état et affichage rafraîchis. */
    private fun podsSetMode(m: Int) {
        withPods { it.setMode(m) }
        lastPodsMode = m
        // envoi forcé : l'app a déjà affiché le mode demandé, elle doit recevoir le mode réel même s'il n'a pas changé (échec)
        main.postDelayed({ pushPodsState(force = true); if (mode == Mode.EXP_PODS || mode == Mode.EXP_MEDIA) render() }, 300)
    }

    private fun podsSetSpatial(on: Boolean) {
        setSpatial(on)
        pushPodsState(force = true)
        if (mode == Mode.EXP_PODS) render()
    }

    private fun btAdapter(): android.bluetooth.BluetoothAdapter? =
        try { app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter } catch (_: Throwable) { null }

    private fun leScanner(): android.bluetooth.le.BluetoothLeScanner? =
        try { btAdapter()?.bluetoothLeScanner } catch (_: Throwable) { null }

    @android.annotation.SuppressLint("MissingPermission")
    private fun connectedPods(): android.bluetooth.BluetoothDevice? = try {
        btAdapter()?.bondedDevices?.firstOrNull { d ->
            AirPodsLink.isAirPods(d) && (d.javaClass.getMethod("isConnected").invoke(d) as Boolean)
        }
    } catch (_: Throwable) { null }

    @android.annotation.SuppressLint("MissingPermission")
    private fun bondedPods(): android.bluetooth.BluetoothDevice? = try {
        btAdapter()?.bondedDevices?.firstOrNull { AirPodsLink.isAirPods(it) }
    } catch (_: Throwable) { null }

    // ---------------------------------------------------------------- AirPods : boîtier ouvert, audio spatial, état pour l'app

    private var caseInfo: CaseInfo? = null
    private var caseScanning: android.bluetooth.le.ScanCallback? = null
    private var lidOpen: Boolean? = null
    private var caseShownAt = 0L
    /** Dernière demande de scan envoyée à l'app (null : aucune depuis le démarrage). */
    private var caseSent: Boolean? = null
    private val caseEnd = Runnable { caseInfo = null; render() }
    private val lidClosed = Runnable { lidOpen = false }

    private fun showCase(c: CaseInfo) {
        caseInfo = c
        main.removeCallbacks(caseEnd)
        main.postDelayed(caseEnd, scaled(if (c.connected) 5000 else 9000))
        render()
    }

    /** Écoute la balise des AirPods tant que l'écran est allumé (mode économe). */
    @android.annotation.SuppressLint("MissingPermission")
    /**
     * Balise du boîtier (BLE, Apple 0x004C, type 0x07) : couvercle, batteries.
     * Deux sources : un scan ici même (seulement si la localisation est active : SystemUI n'a pas
     * déclaré « ne localise pas »), et surtout le scan de l'app MirAi, qui l'a déclaré et marche donc
     * localisation coupée ; elle renvoie chaque balise ici (commande « airpods_beacon »).
     */
    private fun caseScan(on: Boolean) {
        val want = on && glass.podsPopup && bondedPods() != null
        // Le récepteur de l'app est déclaré dans son manifeste : chaque envoi relance son processus.
        // On ne prévient donc que d'un changement (pas d'arrêt répété à chaque extinction sans AirPods).
        if (want != caseSent) try {
            app.sendBroadcast(android.content.Intent("com.mirai.dynamicdot.action.CASE_SCAN")
                .setPackage("com.mirai.dynamicdot").putExtra("on", want))
            caseSent = want
        } catch (t: Throwable) { log("AirPods : app MirAi injoignable pour la balise ($t)") }
        val scanner = leScanner()
        if (!want) {
            caseScanning?.let { cb -> try { scanner?.stopScan(cb) } catch (_: Throwable) {} }
            caseScanning = null
            return
        }
        if (lidOpen == null) lidOpen = false
        if (caseScanning != null || scanner == null) return
        val cb = object : android.bluetooth.le.ScanCallback() {
            override fun onScanResult(type: Int, r: android.bluetooth.le.ScanResult) {
                val d = r.scanRecord?.getManufacturerSpecificData(0x004C) ?: return
                val rssi = r.rssi
                main.post { onBeacon(d, rssi) }
            }
        }
        try {
            val filter = android.bluetooth.le.ScanFilter.Builder()
                .setManufacturerData(0x004C, byteArrayOf(0x07), byteArrayOf(0xFF.toByte())).build()
            val set = android.bluetooth.le.ScanSettings.Builder().setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_BALANCED).build()
            scanner.startScan(listOf(filter), set, cb)
            caseScanning = cb
        } catch (t: Throwable) { log("AirPods : balise non suivie ici ($t)") }
    }

    /** Diagnostic : 20 s de scan sans filtre, résumé dans le journal (balises Apple par type). */
    private fun bleProbe() {
        val scanner = leScanner() ?: run { log("sonde BLE : pas de scanner"); return }
        var all = 0
        val apple = HashMap<String, Int>()
        val cb = object : android.bluetooth.le.ScanCallback() {
            override fun onScanResult(type: Int, r: android.bluetooth.le.ScanResult) {
                all++
                val d = r.scanRecord?.getManufacturerSpecificData(0x004C) ?: return
                val k = if (d.size >= 2) "%02X %02X".format(d[0], d[1]) else "?"
                apple[k] = (apple[k] ?: 0) + 1
                if (d.isNotEmpty() && d[0].toInt() == 0x07) log("sonde BLE : proximité Apple rssi=${r.rssi} ${d.take(12).joinToString(" ") { "%02X".format(it) }}")
            }
            override fun onScanFailed(errorCode: Int) { log("sonde BLE : échec $errorCode") }
        }
        try {
            scanner.startScan(null, android.bluetooth.le.ScanSettings.Builder().setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            log("sonde BLE : démarrée")
        } catch (t: Throwable) { log("sonde BLE : impossible ($t)"); return }
        main.postDelayed({
            try { scanner.stopScan(cb) } catch (_: Throwable) {}
            log("sonde BLE : $all annonces, Apple par type : $apple")
        }, 20000)
    }

    /** Une balise du boîtier (fil principal). La fenêtre s'ouvre quand le couvercle passe de fermé à ouvert. */
    private fun onBeacon(d: ByteArray, rssi: Int) {
        // reçue pour chaque balise alentour (AirPods des voisins compris) : rien n'est formaté si le journal est coupé
        if (dlogOn()) dlog("AirPods : balise reçue (${d.size} octets, rssi=$rssi) ${d.take(10).joinToString(" ") { "%02X".format(it) }}")
        if (d.size < 11 || d[0].toInt() != 0x07) return
        if (rssi < -75) return // seulement un boîtier tout près du téléphone
        val status = d[5].toInt() and 0xFF
        val podsB = d[6].toInt() and 0xFF
        val flagsCase = d[7].toInt() and 0xFF
        val open = ((d[8].toInt() shr 3) and 0x01) == 0
        val flipped = ((status shr 5) and 0x01) == 0
        fun pct(n: Int) = when (n) { in 0..9 -> n * 10 + 5; in 10..14 -> 100; else -> -1 }
        val l = pct(if (flipped) (podsB shr 4) and 0xF else podsB and 0xF)
        val rr = pct(if (flipped) podsB and 0xF else (podsB shr 4) and 0xF)
        val caseLevel = pct(flagsCase and 0xF)
        val flags = (flagsCase shr 4) and 0xF
        // « connectés ici ? » demande plusieurs appels Bluetooth : seulement quand la fenêtre est montrée ou mise à jour
        fun info(connected: Boolean) = CaseInfo(l, rr, caseLevel,
            if (flipped) flags and 0x2 != 0 else flags and 0x1 != 0,
            if (flipped) flags and 0x1 != 0 else flags and 0x2 != 0,
            flags and 0x4 != 0, connected = connected)
        if (dlogOn()) dlog("AirPods : balise rssi=$rssi couvercle=${if (open) "ouvert" else "fermé"} G=$l D=$rr boîtier=$caseLevel")
        main.removeCallbacks(lidClosed); main.postDelayed(lidClosed, 2500)
        val was = lidOpen
        lidOpen = open
        // les deux écouteurs dans les oreilles : ce n'est pas un boîtier qu'on ouvre
        val worn = podsUp && inEar == 2
        if (open && was != true && screenOn && !worn && SystemClock.uptimeMillis() - caseShownAt > 8000) {
            caseShownAt = SystemClock.uptimeMillis()
            log("AirPods : boîtier ouvert (G $l, D $rr, boîtier $caseLevel)")
            showCase(info(connectedPods() != null))
        } else if (mode == Mode.CASE && open) { caseInfo = info(caseInfo?.connected == true || connectedPods() != null); render() }
        else if (!open && mode == Mode.CASE) { main.removeCallbacks(caseEnd); main.postDelayed(caseEnd, 600) }
    }

    /** Fenêtre du boîtier : les trois batteries en anneaux, et « Connecter » s'ils ne sont pas sur ce téléphone. */
    private fun casePanel(): View {
        val c = caseInfo ?: CaseInfo(-1, -1, -1, false, false, false, true)
        val p = panel().apply { setPadding(dp(16), geo.contentTop, dp(16), dp(8)) }
        p.addView(text(bondedPods()?.let { nameOf(it).substringBefore(" de ") } ?: "AirPods", 15f, Palette.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, dp(24)))
        val ringsRow = row().apply { gravity = Gravity.CENTER }
        fun ring(label: String, v: Int, ch: Boolean) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(BatteryRing(ctx, v, ch), LinearLayout.LayoutParams(dp(62), dp(62)))
            addView(text(label, 11.5f, Palette.MUTED), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        }
        ringsRow.add(ring("Gauche", c.left, c.leftCharging))
        ringsRow.add(ring("Droit", c.right, c.rightCharging), start = dp(26))
        ringsRow.add(ring("Boîtier", c.case, c.caseCharging), start = dp(26))
        p.addView(ringsRow, LinearLayout.LayoutParams(-1, dp(92)).apply { topMargin = dp(12) })
        if (!c.connected) {
            p.addView(text("Connecter", 15f, Palette.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = dp(21).toFloat(); setColor(Palette.ELECTRIC) }
                isClickable = true
                setOnClickListener { connectPods(); caseInfo = c.copy(connected = true); render() }
            }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(12) })
        }
        return p
    }

    /** Ramène les AirPods sur ce téléphone (ils étaient sur l'iPhone ou dans le boîtier). */
    private fun connectPods() {
        val d = bondedPods() ?: return
        try {
            d.javaClass.getMethod("connect").invoke(d)
            log("AirPods : connexion demandée")
        } catch (t: Throwable) { log("AirPods : connexion impossible ($t)") }
        main.postDelayed({ if (podsUp) pods?.takeOver() }, 3000)
    }

    /** Audio spatial d'Android (Dolby) pour les AirPods : son placé autour de soi, sans suivi de la tête. */
    private fun spatialAttrs(): Any? {
        val dev = pods?.device ?: connectedPods() ?: return null
        return try {
            val cls = Class.forName("android.media.AudioDeviceAttributes")
            cls.getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
                .newInstance(2 /* ROLE_OUTPUT */, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, dev.address)
        } catch (t: Throwable) { log("audio spatial : $t"); null }
    }

    /** Gardé dans les réglages globaux : l'état survit à un redémarrage de l'interface système. */
    private fun spatialOn(): Boolean = dolbyOn ?: try {
        android.provider.Settings.Global.getInt(app.contentResolver, "mirai_pods_spatial", 0) == 1
    } catch (_: Throwable) { false }

    /**
     * Audio spatial = Dolby Atmos de Samsung en profil « Film » (le plus enveloppant ; 0 auto, 1 film,
     * 2 musique, 3 voix, 4 jeu). Le spatialiseur d'Android, lui, ne traite que le multicanal et,
     * s'il est actif, l'app Son de Samsung coupe Dolby : on le retire donc pour les AirPods.
     */
    private fun setSpatial(on: Boolean) {
        try {
            val sp = app.getSystemService(android.media.AudioManager::class.java).spatializer
            spatialAttrs()?.let { a ->
                val cls = Class.forName("android.media.AudioDeviceAttributes")
                sp.javaClass.getMethod("removeCompatibleAudioDevice", cls).invoke(sp, a)
            }
        } catch (t: Throwable) { dlog("spatialiseur Android : $t") }
        try {
            app.getSystemService(android.media.AudioManager::class.java)
                .setParameters(if (on) "g_effect_dolby_enable=1;g_effect_dolby_profile=1" else "g_effect_dolby_enable=0")
            dolbyOn = on
            try { android.provider.Settings.Global.putInt(app.contentResolver, "mirai_pods_spatial", if (on) 1 else 0) } catch (_: Throwable) {}
            log("AirPods : audio spatial ${if (on) "activé (Dolby Atmos, profil Film)" else "coupé"}")
        } catch (t: Throwable) { log("Dolby Atmos impossible : $t") }
    }

    /** Dolby Atmos (stéréo spatialisée), tel que réglé par MirAi ; null = jamais touché. */
    private var dolbyOn: Boolean? = null

    /** Dernier état diffusé à l'app (voir pushPodsState). */
    private var podsStateSent = ""

    /**
     * État des AirPods envoyé à l'app MirAi (page des Paramètres, bouton du centre de contrôle).
     * Son récepteur est déclaré dans le manifeste (chaque envoi réveille l'app) : on ne diffuse que ce qui change,
     * sauf demande explicite de l'app ([force], commande « airpods_state »).
     */
    private fun pushPodsState(force: Boolean = false) {
        val b = podsBattery
        val spatial = spatialOn()
        PodsBridge.update(podsUp, if (podsUp) (pods?.mode?.takeIf { it > 0 } ?: lastPodsMode) else 0, b?.buds ?: -1, spatial)
        val name = pods?.device?.let { nameOf(it).substringBefore(" de ") } ?: "AirPods"
        val left = b?.left ?: -1; val right = b?.right ?: -1; val case = b?.case ?: -1
        val podMode = pods?.mode ?: 0
        val key = "$podsUp|$name|$left|$right|$case|$podMode|$spatial"
        if (!force && key == podsStateSent) return
        try {
            app.sendBroadcast(android.content.Intent("com.mirai.dynamicdot.action.AIRPODS_STATE").setPackage("com.mirai.dynamicdot")
                .putExtra("up", podsUp)
                .putExtra("name", name)
                .putExtra("left", left).putExtra("right", right).putExtra("case", case)
                .putExtra("mode", podMode).putExtra("spatial", spatial))
            podsStateSent = key
        } catch (_: Throwable) {}
    }

    /**
     * AirPods : Android ne reçoit pas leur batterie. Ils l'annoncent en Bluetooth basse consommation
     * (données Apple 0x004C, type 0x07) : on écoute quelques secondes et on lit l'écouteur le plus bas.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun scanApplePods(dev: android.bluetooth.BluetoothDevice) {
        val scanner = leScanner() ?: return
        var stopped = false
        val cb = object : android.bluetooth.le.ScanCallback() {
            override fun onScanResult(type: Int, r: android.bluetooth.le.ScanResult) {
                if (stopped || r.rssi < -70) return // seulement des écouteurs tout proches
                val d = r.scanRecord?.getManufacturerSpecificData(0x004C) ?: return
                if (d.size != 27 || d[0].toInt() != 0x07) return
                val n = { i: Int -> (d[i / 2].toInt() shr (if (i % 2 == 0) 4 else 0)) and 0xF }
                val flip = (n(10) and 0x2) == 0
                val left = n(if (flip) 12 else 13); val right = n(if (flip) 13 else 12)
                val pct = { v: Int -> if (v == 10) 100 else if (v in 0..9) v * 10 + 5 else -1 }
                val lvl = listOf(pct(left), pct(right)).filter { it >= 0 }.minOrNull() ?: return
                stopped = true
                main.post {
                    try { scanner.stopScan(this) } catch (_: Throwable) {}
                    log("écouteurs : batterie lue en BLE ($lvl %)")
                    if (dev == headset && SystemClock.uptimeMillis() - headsetAt < 8000) showFlash(FlashInfo(FlashInfo.Kind.HEADPHONES, nameOf(dev), lvl), 2600)
                }
            }
        }
        try {
            val filter = android.bluetooth.le.ScanFilter.Builder().setManufacturerData(0x004C, byteArrayOf(0x07), byteArrayOf(0xFF.toByte())).build()
            val set = android.bluetooth.le.ScanSettings.Builder().setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(listOf(filter), set, cb)
            main.postDelayed({ if (!stopped) { stopped = true; try { scanner.stopScan(cb) } catch (_: Throwable) {} } }, 6000)
        } catch (t: Throwable) { log("écouteurs : lecture BLE impossible : $t") }
    }

    // ---------------------------------------------------------------- AirPods (canal de contrôle)

    private var pods: AirPodsLink? = null
    private var podsUp = false
    private var podsOpen = false
    private var podsBattery: AirPodsLink.Battery? = null
    private var inEar = -1
    private var pausedByEar = false
    private val podsClose = Runnable { podsOpen = false; render() }
    private fun bumpPods() { main.removeCallbacks(podsClose); main.postDelayed(podsClose, scaled(8000)) }

    /**
     * Canal coupé : l'état des oreilles repart de zéro. Sinon, à la reconnexion (parfois des heures après),
     * le premier relevé « deux écouteurs portés » relançait la lecture mise en pause autrefois.
     */
    private fun resetEar() {
        inEar = -1
        pausedByEar = false
    }

    @android.annotation.SuppressLint("MissingPermission", "HardwareIds")
    private var linkUpAt = 0L
    private var podsTodo: ((AirPodsLink) -> Unit)? = null

    /** Agit sur les AirPods ; si le canal n'est pas ouvert, l'ouvre d'abord puis agit. */
    private fun withPods(action: (AirPodsLink) -> Unit) {
        val p = podsLink()
        if (p != null && podsUp) { action(p); return }
        val dev = connectedPods() ?: run { log("AirPods : pas connectés, commande ignorée"); return }
        podsTodo = action
        log("AirPods : canal fermé, réouverture avant la commande")
        p?.connect(dev)
    }

    /**
     * AirPods faibles, comme sur l'iPhone : pilule rouge quand l'écouteur le plus bas (porté, hors charge)
     * passe à 20 %, puis à 10 %. Une seule fois par seuil, jusqu'à ce qu'ils soient rechargés.
     */
    private var podsLowAt = 101

    /**
     * Boîtier ouvert, détecté par le canal des AirPods : appairés à ce téléphone, ils n'émettent pas la balise
     * « boîtier » (type 0x07) que voit l'iPhone. Mais ouvrir le couvercle les reconnecte : s'ils se reconnectent
     * avec les deux écouteurs encore dans le boîtier, c'est qu'on vient de l'ouvrir. La pop-up montre alors la
     * charge qu'ils envoient eux-mêmes (écouteurs et boîtier).
     */
    private var caseWatchUntil = 0L
    private var earL = -1
    private var earR = -1
    private fun caseOpenedCheck() {
        val now = SystemClock.uptimeMillis()
        if (now > caseWatchUntil || earL != 2 || earR != 2) return
        val b = podsBattery ?: return
        if (b.case < 0 && b.left < 0 && b.right < 0) return
        caseWatchUntil = 0L
        if (!screenOn || !glass.podsPopup || now - caseShownAt < 8000) return
        caseShownAt = now
        log("AirPods : boîtier ouvert, reconnectés (G ${b.left}, D ${b.right}, boîtier ${b.case})")
        flash = null
        showCase(CaseInfo(b.left, b.right, b.case, b.leftCharging, b.rightCharging, b.caseCharging, connected = true))
    }
    private fun podsLowAlert(before: AirPodsLink.Battery?, b: AirPodsLink.Battery) {
        val worn = listOfNotNull(
            b.left.takeIf { it >= 0 && !b.leftCharging },
            b.right.takeIf { it >= 0 && !b.rightCharging },
        )
        val low = worn.minOrNull() ?: return
        if (low > 20) { podsLowAt = 101; return }
        val step = if (low <= 10) 10 else 20
        // pas au tout premier relevé s'ils étaient déjà faibles en se connectant : la pilule « Connectés » le montre
        if (before == null) { podsLowAt = step; return }
        if (step >= podsLowAt) return
        podsLowAt = step
        log("AirPods : batterie faible ($low %)")
        if (::host.isInitialized) host.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        showFlash(FlashInfo(FlashInfo.Kind.PODS_LOW, "Batterie faible", low), 3200)
    }

    private fun podsLink(): AirPodsLink? {
        pods?.let { return it }
        val adapter = btAdapter() ?: return null
        val mac = (try { adapter.address } catch (_: Throwable) { null })?.takeIf { it != "02:00:00:00:00:00" }
            ?: android.provider.Settings.Secure.getString(app.contentResolver, "bluetooth_address").orEmpty()
        return AirPodsLink(adapter, mac.uppercase(), main, object : AirPodsLink.Listener {
            override fun onLink(up: Boolean, error: String?) {
                podsUp = up
                if (up) { linkUpAt = SystemClock.uptimeMillis(); caseWatchUntil = linkUpAt + 8000 } else { earL = -1; earR = -1; resetEar() }
                log(if (up) "AirPods : canal de contrôle connecté" else "AirPods : canal fermé${error?.let { " ($it)" } ?: ""}")
                val todo = podsTodo; podsTodo = null
                if (up) todo?.let { t -> pods?.let(t) }
                pushPodsState()
                if (!up && mode == Mode.EXP_PODS) { podsOpen = false; render() }
            }
            override fun onBattery(b: AirPodsLink.Battery) {
                val first = podsBattery == null
                val before = podsBattery
                podsBattery = b
                pushPodsState()
                podsLowAlert(before, b)
                caseOpenedCheck()
                if (first) log("AirPods : batterie G ${b.left} %, D ${b.right} %, boîtier ${b.case} %")
                val dev = pods?.device
                if (first && dev != null && flash?.kind == FlashInfo.Kind.HEADPHONES && b.buds >= 0) showFlash(FlashInfo(FlashInfo.Kind.HEADPHONES, nameOf(dev), b.buds), 2600)
                else if (mode == Mode.EXP_PODS) render()
            }
            override fun onMode(m: Int) {
                val shown = lastPodsMode
                lastPodsMode = m
                pushPodsState()
                if (mode == Mode.EXP_PODS || mode == Mode.EXP_MEDIA) { render(); if (mode == Mode.EXP_PODS) return }
                // changé depuis l'écouteur (appui long) : pilule comme sur l'iPhone.
                // Pas juste après la connexion : les AirPods annoncent alors leur mode, ce n'est pas un changement
                // (la pilule « Connectés » doit passer seule).
                val justLinked = SystemClock.uptimeMillis() - linkUpAt < 5000
                if (shown != 0 && shown != m && !justLinked) showFlash(FlashInfo(FlashInfo.Kind.LISTEN, PodsBridge.modeName(m), m), 1800)
            }
            override fun onEar(primary: Int, secondary: Int) {
                earL = primary; earR = secondary
                caseOpenedCheck()
                val n = listOf(primary, secondary).count { it == 0 }
                val prev = inEar
                inEar = n
                if (prev < 0) return
                val mc = mediaController
                if (!glass.podsEarPause) return
                if (n < prev && n < 2 && media?.playing == true && mc != null) {
                    log("AirPods : écouteur retiré, pause"); pausedByEar = true; mc.transportControls.pause()
                } else if (n == 2 && pausedByEar && mc != null) {
                    log("AirPods : écouteurs remis, lecture"); pausedByEar = false; mc.transportControls.play()
                }
            }
            override fun onTakenBy(name: String) {
                log("AirPods : passés sur $name")
                showFlash(FlashInfo(FlashInfo.Kind.HEADPHONES, "Sur $name"), 2200)
            }
        }).also { pods = it }
    }

    private var lastPodsMode = 0

    private fun modeGlyph(m: Int) = when (m) {
        2 -> Glyph.Kind.ANC; 3 -> Glyph.Kind.TRANSPARENCY; 4 -> Glyph.Kind.ADAPTIVE; else -> Glyph.Kind.NOISE_OFF
    }

    /** AirPods dépliés : batterie de chaque élément, puis les quatre modes d'écoute. */
    private fun podsPanel(): View {
        val b = podsBattery
        val p = panel().apply { setPadding(dp(16), geo.contentTop, dp(16), dp(6)) }
        val head = row()
        head.add(glyph(Glyph.Kind.HEADPHONES, Palette.WHITE, bg = 0x26FFFFFF), dp(40))
        head.add(text(pods?.device?.let { nameOf(it) }?.substringBefore(" de ") ?: "AirPods", 15f, Palette.WHITE, bold = true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, weight = 1f, start = dp(12))
        fun cell(label: String, v: Int, ch: Boolean) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(text(if (v >= 0) "$v %" else "—", 13f, if (ch) Palette.GREEN else if (v in 0..20) Palette.RED else Palette.WHITE, bold = true).apply { fontFeatureSettings = "tnum" })
            addView(text(label, 10.5f, Palette.MUTED))
        }
        if (b != null) {
            head.add(cell("G", b.left, b.leftCharging), start = dp(8))
            head.add(cell("D", b.right, b.rightCharging), start = dp(12))
            head.add(cell("Boîtier", b.case, b.caseCharging), start = dp(12))
        }
        p.addView(head, LinearLayout.LayoutParams(-1, dp(44)))
        val modes = row().apply { weightSum = 4f }
        val cur = pods?.mode ?: 0
        for (m in listOf(1, 3, 4, 2)) {
            val on = m == cur
            modes.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(if (on) Palette.WHITE else 0x1FFFFFFF) }
                addView(ImageView(ctx).apply { setImageDrawable(Glyph(modeGlyph(m), if (on) Palette.PILL else Palette.WHITE)) }, LinearLayout.LayoutParams(dp(22), dp(22)))
                addView(text(when (m) { 1 -> "Désactivé"; 2 -> "Réduction"; 3 -> "Transparence"; else -> "Adaptatif" }, 10.5f, if (on) Palette.PILL else Palette.WHITE).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
                isClickable = true
                setOnClickListener { pods?.setMode(m); lastPodsMode = m; bumpPods(); main.postDelayed({ render() }, 120) }
            }, LinearLayout.LayoutParams(0, dp(62), 1f).apply { marginStart = if (m == 1) 0 else dp(6) })
        }
        p.addView(modes, LinearLayout.LayoutParams(-1, dp(62)).apply { topMargin = dp(12) })
        val sp = spatialOn()
        p.addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(17).toFloat(); setColor(if (sp) 0x334C5BFF else 0x1FFFFFFF) }
            setPadding(dp(14), 0, dp(14), 0)
            add(text("Audio spatial", 13f, Palette.WHITE, bold = true), weight = 1f)
            add(text(if (sp) "Activé" else "Désactivé", 12.5f, if (sp) Palette.LILAC else Palette.MUTED))
            isClickable = true
            setOnClickListener { setSpatial(!sp); bumpPods(); render() }
        }, LinearLayout.LayoutParams(-1, dp(34)).apply { topMargin = dp(10) })
        return p
    }

    private fun nameOf(d: android.bluetooth.BluetoothDevice): String =
        try { d.alias ?: d.name ?: "Écouteurs" } catch (_: Throwable) { "Écouteurs" }

    // ---------------------------------------------------------------- lampe torche

    /** true = vient de s'allumer, false = vient de s'éteindre, null = rien à montrer. */
    private var torch: Boolean? = null
    private var torchOn: Boolean? = null
    private val torchEnd = Runnable { torch = null; render() }

    private fun watchTorch() {
        try {
            val cm = app.getSystemService(android.hardware.camera2.CameraManager::class.java)
            cm.registerTorchCallback(object : android.hardware.camera2.CameraManager.TorchCallback() {
                override fun onTorchModeChanged(id: String, enabled: Boolean) {
                    main.post {
                        val was = torchOn
                        torchOn = enabled
                        if (was == null && !enabled) return@post // premier état, lampe éteinte : rien à montrer
                        if (was == enabled) return@post
                        log("Dot : lampe ${if (enabled) "allumée" else "éteinte"}")
                        torch = enabled
                        main.removeCallbacks(torchEnd)
                        main.postDelayed(torchEnd, scaled(if (enabled) 2200 else 1500))
                        render()
                        pill.nudge(0.05f)
                    }
                }
            }, main)
        } catch (t: Throwable) { log("lampe torche non suivie : $t") }
    }

    // ---------------------------------------------------------------- contenus

    private fun compact(left: View, right: View): View {
        val f = FrameLayout(ctx)
        val s = geo.compactH - dp(8)
        f.addView(left, FrameLayout.LayoutParams(s, s, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = dp(5)
        })
        f.addView(right, FrameLayout.LayoutParams(
            when (right) { is EqView -> dp(27); is LockView -> dp(19); else -> ViewGroup.LayoutParams.WRAP_CONTENT },
            when (right) { is EqView -> (s * 0.62f).toInt(); is LockView -> dp(19); else -> ViewGroup.LayoutParams.WRAP_CONTENT },
            Gravity.END or Gravity.CENTER_VERTICAL
        ).apply { marginEnd = dp(12) })
        return f
    }

    private fun panel(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), geo.contentTop, dp(16), dp(12))
    }

    private fun row(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun column(top: View, bottom: View): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(top)
        addView(bottom, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
    }

    private fun LinearLayout.add(v: View, size: Int? = null, weight: Float = 0f, start: Int = 0) {
        val lp = if (weight > 0f) LinearLayout.LayoutParams(0, -2, weight)
        else LinearLayout.LayoutParams(size ?: -2, size ?: -2)
        lp.marginStart = start
        addView(v, lp)
    }

    private fun mediaPanel(): View {
        val m = media
        val p = panel()
        val top = row()
        top.add(roundImage(m?.art, null, 12).also { artViews += it; shownArt = m?.art }, dp(52))
        top.add(column(
            text(m?.title ?: "", 15f, Palette.WHITE, bold = true),
            text(m?.artist ?: "", 13f, Palette.MUTED)
        ), weight = 1f, start = dp(12))
        val e = eq()
        top.addView(e, LinearLayout.LayoutParams(dp(30), dp(18)).apply { marginStart = dp(10) })
        p.addView(top, LinearLayout.LayoutParams(-1, dp(52)))

        // Barre de progression (blanche sur piste grise), comme dans la vidéo
        p.addView(ProgressLine(ctx) {
            val mi = media ?: return@ProgressLine 0f
            if (mi.duration <= 0) return@ProgressLine 0f
            val now = if (mi.playing) (SystemClock.elapsedRealtime() - mi.posTime) * mi.speed else 0f
            ((mi.position + now) / mi.duration).toFloat().coerceIn(0f, 1f)
        }.apply { color = accent() }, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(12) })

        // Temps écoulé et restant sous la barre, comme sur l'iPhone
        val times = row()
        val elapsed = text("", 11f, Palette.MUTED).apply { fontFeatureSettings = "tnum" }
        val remain = text("", 11f, Palette.MUTED).apply { fontFeatureSettings = "tnum"; gravity = Gravity.END }
        times.add(elapsed, weight = 1f)
        times.add(remain, weight = 1f)
        p.addView(times, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        val tick = object : Runnable {
            override fun run() {
                val mi = media
                if (mi != null && mi.duration > 0) {
                    val now = if (mi.playing) ((SystemClock.elapsedRealtime() - mi.posTime) * mi.speed).toLong() else 0L
                    val pos = (mi.position + now).coerceIn(0, mi.duration)
                    elapsed.text = clock(pos); remain.text = "-" + clock(mi.duration - pos)
                } else { elapsed.text = ""; remain.text = "" }
                if (elapsed.isAttachedToWindow) elapsed.postDelayed(this, 500)
            }
        }
        elapsed.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.post(tick) }
            override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(tick) }
        })

        val controls = row().apply { gravity = Gravity.CENTER }
        // « J'aime » (si l'app le propose) à gauche, sortie audio à droite
        val like = likeAction()
        val likeBtn = button(if (like?.second == true) Glyph.Kind.HEART_FILLED else Glyph.Kind.HEART, dp(34)) {
            toggleLike(); main.postDelayed({ signature = ""; render() }, 450)
        }.apply { alpha = if (like != null) 1f else 0f; isEnabled = like != null }
        controls.add(likeBtn, dp(38))
        if (podsUp) controls.addView(View(ctx), LinearLayout.LayoutParams(dp(44), 1))
        controls.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        val prev = button(Glyph.Kind.PREV, dp(40)) { prevPressedAt = SystemClock.uptimeMillis(); mediaController?.transportControls?.skipToPrevious() }
        val play = button(Glyph.Kind.PLAY, dp(48)) {
            val c = mediaController?.transportControls ?: return@button
            if (media?.playing == true) c.pause() else c.play()
        }
        val next = button(Glyph.Kind.NEXT, dp(40)) { mediaController?.transportControls?.skipToNext() }
        playBtn = play
        controls.add(prev, dp(44))
        controls.add(play, dp(52), start = dp(22))
        controls.add(next, dp(44), start = dp(22))
        controls.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        // AirPods connectés : leur mode d'écoute, à côté de la sortie audio (touche = panneau AirPods)
        if (podsUp) controls.add(button(modeGlyph(lastPodsMode), dp(34)) { podsOpen = true; bumpPods(); render() }, dp(38))
        controls.add(button(if (btAudio()) Glyph.Kind.HEADPHONES else Glyph.Kind.SPEAKER, dp(34)) { openOutputSwitcher() }, dp(38), start = if (podsUp) dp(6) else 0)
        p.addView(controls, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(2) })
        return p
    }

    private fun clock(ms: Long): String {
        val t = ms / 1000
        return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
    }

    // ---------------------------------------------------------------- j'aime, sortie audio

    private val LIKE_WORDS = listOf("like", "love", "heart", "favori", "favorite", "aime", "thumb", "coeur", "cœur", "collection", "saved")
    private val UNLIKE_WORDS = listOf("remove", "retirer", "supprimer", "unlike", "dislike", "déjà", "saved", "liked", "unfav")

    /** Action « j'aime » de l'app (Spotify, YouTube Music…) et si le morceau est déjà aimé. */
    private fun likeAction(): Pair<Any, Boolean>? {
        val c = mediaController ?: return null
        // note « cœur » standard d'Android
        if (c.ratingType == android.media.Rating.RATING_HEART) {
            // dernières métadonnées reçues : les redemander recopierait toute la pochette pour une note
            val r = (lastMd ?: c.metadata)?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            return "rating" to (r?.hasHeart() == true)
        }
        val acts = c.playbackState?.customActions.orEmpty()
        val a = acts.firstOrNull { ca ->
            val k = (ca.name.toString() + " " + ca.action).lowercase()
            LIKE_WORDS.any { k.contains(it) } && !k.contains("shuffle") && !k.contains("repeat")
        } ?: return null
        val k = (a.name.toString() + " " + a.action).lowercase()
        return a to UNLIKE_WORDS.any { k.contains(it) }
    }

    private fun toggleLike() {
        val c = mediaController ?: return
        val (a, liked) = likeAction() ?: return
        try {
            if (a == "rating") c.transportControls.setRating(android.media.Rating.newHeartRating(!liked))
            else (a as PlaybackState.CustomAction).let { c.transportControls.sendCustomAction(it, it.extras) }
            log("Dot : j'aime ${if (liked) "retiré" else "ajouté"}")
            pill.nudge(0.04f)
        } catch (t: Throwable) { log("j'aime impossible : $t") }
    }

    /** Son en Bluetooth (écouteurs, enceinte) plutôt que sur le haut-parleur. */
    private fun btAudio(): Boolean = try {
        val am = app.getSystemService(android.media.AudioManager::class.java)
        am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    } catch (_: Throwable) { false }

    /** Choix de la sortie audio (comme le bouton AirPlay) : panneau « Sortie multimédia » du système. */
    private fun openOutputSwitcher() {
        val pkg = mediaController?.packageName.orEmpty()
        try {
            app.sendBroadcast(android.content.Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                .setPackage(app.packageName).putExtra("package_name", pkg))
            log("Dot : sortie audio ($pkg)")
        } catch (t: Throwable) { log("sortie audio impossible : $t") }
        userExpanded = false
        render()
    }

    private fun timerPanel(): View {
        val t = timer!!
        val p = panel()
        val r = row()
        r.add(glyph(Glyph.Kind.TIMER, Palette.ORANGE, bg = 0x33FFB224), dp(42))
        r.add(column(
            text(t.label, 13f, Palette.MUTED),
            chrono(t.whenMs, t.countDown, 24f, Palette.ORANGE)
        ), weight = 1f, start = dp(12))
        t.actions.forEach { (label, pi) ->
            r.add(chip(label) { fire(pi); bumpCollapse() }, start = dp(8))
        }
        p.addView(r, LinearLayout.LayoutParams(-1, dp(54)))
        return p
    }

    private fun callPanel(incoming: Boolean): View {
        val c = call!!
        val p = panel()
        val r = row()
        r.add(avatar(c.name), dp(44))
        r.add(column(
            text(c.name, 16f, Palette.WHITE, bold = true),
            if (incoming) text("Appel entrant", 13f, Palette.MUTED)
            else if (c.showTimer) chrono(c.whenMs, false, 13f, Palette.GREEN)
            else text("Appel en cours", 13f, Palette.GREEN)
        ), weight = 1f, start = dp(12))
        val end = if (incoming) c.decline else c.hangUp
        r.add(roundButton(Glyph.Kind.HANG_UP, Palette.RED) { end?.let(::fire) }, dp(46), start = dp(10))
        if (incoming) {
            r.add(roundButton(Glyph.Kind.PHONE, Palette.GREEN) { c.answer?.let(::fire) }, dp(46), start = dp(12))
        }
        p.addView(r, LinearLayout.LayoutParams(-1, dp(54)))
        return p
    }

    /** Réveil qui sonne : nom, détail, et ses deux boutons (Répéter, Arrêter). */
    private fun alarmPanel(): View {
        val a = alarm!!
        val p = panel().apply { setPadding(dp(16), geo.contentTop, dp(16), dp(18)) }
        val r = row()
        r.add(glyph(Glyph.Kind.TIMER, Palette.ORANGE, bg = 0x33FFB224), dp(44))
        r.add(column(text(a.title, 16f, Palette.WHITE, bold = true), text(a.text.ifBlank { clockNow() }, 13f, Palette.MUTED)), weight = 1f, start = dp(12))
        p.addView(r, LinearLayout.LayoutParams(-1, dp(54)))
        val b = row()
        a.actions.forEachIndexed { i, (label, pi) ->
            val primary = i == a.actions.lastIndex
            b.addView(pillButton(label, if (primary) Palette.ORANGE else Palette.CHIP, if (primary) Palette.PILL else Palette.WHITE) { fire(pi) },
                LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (i > 0) marginStart = dp(10) })
        }
        p.addView(b, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(12) })
        return p
    }

    private fun clockNow(): String = android.text.format.DateFormat.getTimeFormat(app).format(java.util.Date())

    private fun pillButton(label: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(ctx).apply {
        text = label; textSize = 15f; setTextColor(fg); gravity = Gravity.CENTER; maxLines = 1
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(bg) }
        isClickable = true; setOnClickListener { onClick() }
    }

    /**
     * Bandeau de message : photo (ou icône de l'app), expéditeur, app, aperçu sur deux lignes,
     * et « Répondre » quand l'app propose la réponse directe.
     */
    private fun alertPanel(): View {
        val a = alert!!
        val p = panel().apply { setPadding(dp(16), geo.contentTop, dp(16), dp(16)) }
        val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val icon = if (a.iconIsAppIcon) roundImage(null, a.icon, 21)
        else ImageView(ctx).apply {
            setImageDrawable(a.icon)
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Palette.CHIP) }
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        r.addView(icon, LinearLayout.LayoutParams(dp(42), dp(42)))
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        head.addView(text(a.title, 15f, Palette.WHITE, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        val meta = if (a.title == "Envoyé") "" else listOf(a.app, "maintenant").filter { it.isNotBlank() }.joinToString(" · ")
        head.addView(text(meta, 11.5f, 0x8CFFFFFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        val body = text(a.text, 13.5f, 0xE0FFFFFF.toInt()).apply { maxLines = 2; setLineSpacing(0f, 1.08f) }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(head, LinearLayout.LayoutParams(-1, -2))
            addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        }
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        p.addView(r, LinearLayout.LayoutParams(-1, dp(ALERT_BODY)))
        when {
            replying -> p.addView(replyRow(a), LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(10) })
            canReply() -> p.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0x1FFFFFFF) }
                addView(ImageView(ctx).apply { setImageDrawable(Glyph(Glyph.Kind.REPLY, Palette.WHITE)) }, LinearLayout.LayoutParams(dp(18), dp(18)))
                addView(text("Répondre", 14f, Palette.WHITE, bold = true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
                isClickable = true; setOnClickListener { startReply() }
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(10) })
        }
        return p
    }

    /** Champ de réponse et bouton d'envoi (le clavier s'ouvre tout seul). */
    private fun replyRow(a: AlertInfo): View {
        val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val send = ImageView(ctx).apply {
            setImageDrawable(Glyph(Glyph.Kind.SEND, Palette.WHITE))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Palette.ELECTRIC) }
            setPadding(dp(11), dp(11), dp(11), dp(11))
            alpha = 0.4f
        }
        val field = android.widget.EditText(ctx).apply {
            hint = "Message${if (a.title.isNotBlank()) " à " + a.title else ""}"
            setHintTextColor(0x73FFFFFF); setTextColor(Palette.WHITE); textSize = 15f
            maxLines = 1; isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            background = GradientDrawable().apply { cornerRadius = dp(23).toFloat(); setColor(0x1FFFFFFF) }
            setPadding(dp(18), 0, dp(18), 0)
            setOnEditorActionListener { v, _, _ -> sendReply(v.text.toString()); true }
            setOnKeyListener { _, code, e ->
                if (code == android.view.KeyEvent.KEYCODE_BACK && e.action == android.view.KeyEvent.ACTION_UP) {
                    endReply(); alert = null; render(); true
                } else false
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    send.animate().alpha(if (e.isNullOrBlank()) 0.4f else 1f).setDuration(140).start()
                    // on écrit : le bandeau reste ouvert
                    main.removeCallbacks(alertEnd); main.postDelayed(alertEnd, 90_000)
                }
            })
        }
        send.isClickable = true
        send.setOnClickListener { sendReply(field.text.toString()) }
        r.addView(field, LinearLayout.LayoutParams(0, -1, 1f))
        r.addView(send, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(8) })
        replyField = field
        field.postDelayed({
            if (replyField !== field) return@postDelayed
            field.requestFocus()
            ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(field, 0)
            field.windowInsetsController?.show(android.view.WindowInsets.Type.ime())
        }, 180)
        return r
    }

    // ---------------------------------------------------------------- briques

    private fun text(s: CharSequence, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        textSize = size
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun chrono(whenMs: Long, countDown: Boolean, size: Float, color: Int) = Chronometer(ctx).apply {
        base = SystemClock.elapsedRealtime() + (whenMs - System.currentTimeMillis())
        isCountDown = countDown
        textSize = size
        setTextColor(color)
        includeFontPadding = false
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
        start()
    }

    private fun glyph(kind: Glyph.Kind, color: Int, bg: Int? = null) = ImageView(ctx).apply {
        setImageDrawable(Glyph(kind, color))
        if (bg != null) {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
            setPadding(dp(9), dp(9), dp(9), dp(9))
        } else {
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
    }

    private fun button(kind: Glyph.Kind, size: Int, onClick: () -> Unit) = ImageView(ctx).apply {
        setImageDrawable(Glyph(kind, Palette.WHITE))
        val pad = size / 5
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT) }
        isClickable = true
        setOnClickListener { onClick(); bumpCollapse() }
    }

    private fun roundButton(kind: Glyph.Kind, color: Int, onClick: () -> Unit) = ImageView(ctx).apply {
        setImageDrawable(Glyph(kind, Palette.WHITE))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        setPadding(dp(11), dp(11), dp(11), dp(11))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun chip(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 13f
        setTextColor(Palette.WHITE)
        maxLines = 1
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Palette.CHIP) }
        setPadding(dp(14), dp(8), dp(14), dp(8))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun avatar(name: String) = TextView(ctx).apply {
        text = name.trim().take(1).uppercase()
        textSize = 18f
        setTextColor(Palette.WHITE)
        gravity = Gravity.CENTER
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR, intArrayOf(Palette.ELECTRIC, Palette.LILAC)
        ).apply { shape = GradientDrawable.OVAL }
    }

    private fun eq() = EqView(ctx, accent()).also { eqViews += it }

    private var accentArt: Bitmap? = null
    private var accentColor = Palette.LILAC

    /** Couleur de la pochette (la plus vive et lumineuse), pour l'égaliseur et la barre de lecture. */
    private fun accent(): Int {
        val art = media?.art ?: return Palette.LILAC
        if (art === accentArt) return accentColor
        accentArt = art
        accentColor = try {
            val src = if (art.config == Bitmap.Config.HARDWARE) art.copy(Bitmap.Config.ARGB_8888, false) else art
            val small = Bitmap.createScaledBitmap(src, 24, 24, true)
            val px = IntArray(24 * 24)
            small.getPixels(px, 0, 24, 0, 0, 24, 24)
            // images intermédiaires rendues tout de suite (createScaledBitmap peut renvoyer sa source : jamais la pochette)
            if (small !== art) small.recycle()
            if (src !== art && src !== small) src.recycle()
            val hsv = FloatArray(3)
            val score = FloatArray(px.size)
            for (i in px.indices) {
                android.graphics.Color.colorToHSV(px[i], hsv)
                score[i] = hsv[1] * (0.35f + hsv[2])
            }
            // les 40 pixels les plus vifs, du plus vif au moins vif (à égalité, l'ordre de l'image), sans liste d'objets
            var best = -1f; var r = 0f; var g = 0f; var b = 0f; var n = 0f
            val taken = BooleanArray(px.size)
            repeat(40) {
                var k = -1
                for (i in px.indices) if (!taken[i] && (k < 0 || score[i] > score[k])) k = i
                taken[k] = true
                val c = px[k]
                if (score[k] > best) best = score[k]
                r += android.graphics.Color.red(c); g += android.graphics.Color.green(c); b += android.graphics.Color.blue(c); n++
            }
            val avg = android.graphics.Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
            android.graphics.Color.colorToHSV(avg, hsv)
            if (best < 0.12f) Palette.LILAC else {
                // lisible sur le noir du Dot : assez lumineuse, saturation gardée
                hsv[2] = hsv[2].coerceAtLeast(0.85f); hsv[1] = hsv[1].coerceIn(0.35f, 0.85f)
                android.graphics.Color.HSVToColor(hsv)
            }
        } catch (t: Throwable) { Palette.LILAC }
        return accentColor
    }

    private fun roundImage(bmp: Bitmap?, d: Drawable?, radiusDp: Int) = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        when {
            bmp != null -> setImageBitmap(bmp)
            d != null -> setImageDrawable(d)
            else -> background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(Palette.ELECTRIC, Palette.LILAC)
            )
        }
        val r = dp(radiusDp).toFloat()
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, r)
        }
        clipToOutline = true
    }

    companion object {
        /** Même type de fenêtre que les coins arrondis de SystemUI : au-dessus de la barre d'état. */
        // TYPE_NAVIGATION_BAR_PANEL (FIRST_SYSTEM_WINDOW + 24), caché dans le SDK public
        const val WINDOW_TYPE = WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW + 24
        const val ALERT_MS = 4500L
        const val ALERT_REPLY_MS = 6500L
        const val ALERT_BODY = 58
        /** Seuil de batterie faible annoncé par le Dot. */
        const val LOW_LEVEL = 20
        const val EXPANDED_MS = 6000L
        const val PAUSED_VISIBLE_MS = 15000L
        /** Le Dot n'est pas en verre (choix MirAi) ; le code reste là si on change d'avis. */
        const val DOT_GLASS = false
        /**
         * Fenêtre de taille fixe + zone tactile : désactivé. Essayé sur le S7 : Android demande bien la
         * zone mais ne l'applique pas, la fenêtre reste tactile partout et bloquerait le haut des apps.
         */
        const val FIXED_WINDOW = false
        const val ACTION_CONTROL = "com.mirai.dynamicdot.action.CONTROL"
        @Volatile var instance: DotController? = null
        @Volatile var shadeRoot: java.lang.ref.WeakReference<View>? = null

        /** ROM Samsung One UI (UN1CA…) : ses volets ont leur propre style, on ne les remplace pas. */
        val ONE_UI: Boolean by lazy {
            try {
                (XposedHelpers.callStaticMethod(Class.forName("android.os.SystemProperties"), "get", "ro.build.version.oneui", "") as String).isNotEmpty()
            } catch (t: Throwable) { false }
        }
        const val PERMISSION_CONTROL = "com.mirai.dynamicdot.permission.CONTROL"
        const val ACTION_HOME = "com.mirai.dynamicdot.action.HOME"

        val QUIET_CATEGORIES = setOf(
            Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SYSTEM, Notification.CATEGORY_STATUS,
        )
        val ANSWER_WORDS = listOf("répond", "repond", "answer", "accept", "décroch", "decroch")
        val DECLINE_WORDS = listOf("refus", "déclin", "declin", "reject", "rejet", "ignor")
        const val SOMA_MAX_LINES = 6
        val STOP_WORDS = listOf("arrêt", "arret", "stop", "terminer")
        val NAV_APPS = setOf("com.google.android.apps.maps", "com.waze", "com.google.android.apps.mapslite")
        val HANG_UP_WORDS = listOf("raccroch", "hang", "terminer", "end call", "fin de l")
    }
}

/** Écouteur de notifications enregistré « comme le système » depuis SystemUI. */
class DotListener(private val c: DotController) : NotificationListenerService() {
    override fun onListenerConnected() { c.onConnected(this) }
    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap?) { c.onPosted(sbn, rankingMap) }
    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?) { c.onRemoved(sbn) }
}
