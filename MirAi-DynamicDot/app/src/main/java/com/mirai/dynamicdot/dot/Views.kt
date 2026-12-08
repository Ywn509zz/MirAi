package com.mirai.dynamicdot.dot

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import com.mirai.dynamicdot.glass.GlassRenderer
import com.mirai.dynamicdot.glass.GlassSettings
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Ressort amorti, réglé façon HyperOS : démarrage vif, un seul léger dépassement (~5 %)
 * puis un retour doux, sans oscillation visible.
 */
class Spring(private val w: Double = 7.2, private val z: Double = 0.74) : TimeInterpolator {
    override fun getInterpolation(t: Float): Float {
        if (t >= 1f) return 1f
        val wd = w * Math.sqrt(1 - z * z)
        val x = 1.0 - exp(-z * w * t * 1.9) * (cos(wd * t * 1.9) + z * w / wd * sin(wd * t * 1.9))
        return x.toFloat()
    }
}

/**
 * Forme de la pilule + bulle secondaire, en champ de distance (SDF) : les deux
 * formes se fondent comme deux gouttes (union lisse) quand elles sont proches,
 * d'où le « cou » qui s'étire quand la bulle se détache. Dessine aussi le contour.
 */
private const val BLOB_AGSL = """
    uniform float4 s1;      // centre x, y, demi-largeur, demi-hauteur
    uniform float  r1;
    uniform float4 s2;      // bulle (demi-largeur 0 = absente)
    uniform float  r2;
    uniform float  k;       // largeur de fusion
    uniform float4 fillColor;
    uniform float4 rimColor;
    uniform float  rimW;

    float sdBox(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + r;
        return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
    }
    float smin(float a, float b, float kk) {
        float h = clamp(0.5 + 0.5 * (b - a) / kk, 0.0, 1.0);
        return mix(b, a, h) - kk * h * (1.0 - h);
    }
    half4 main(float2 p) {
        float d = sdBox(p - s1.xy, s1.zw, r1);
        if (s2.z > 0.0) {
            float d2 = sdBox(p - s2.xy, s2.zw, r2);
            d = (k > 0.5) ? smin(d, d2, k) : min(d, d2);
        }
        float cov = clamp(0.5 - d, 0.0, 1.0);
        if (cov <= 0.0) return half4(0.0);
        float rim = clamp(1.0 - abs(d + rimW * 0.5) / (rimW * 0.5 + 0.6), 0.0, 1.0) * rimColor.a;
        float3 c = mix(fillColor.rgb, rimColor.rgb, rim);
        float a = max(fillColor.a, rim);
        return half4(half3(c * a * cov), half(a * cov));
    }
"""

/**
 * La pilule. Elle dessine sa forme elle-même (avec la bulle secondaire et le
 * contour), découpe son contenu dedans et anime sa taille sans redimensionner
 * la fenêtre à chaque image.
 */
@SuppressLint("ViewConstructor")
class PillView(ctx: Context, var geo: Geometry, private val c: DotController) : FrameLayout(ctx) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.PILL }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private var blob: RuntimeShader? = try { RuntimeShader(BLOB_AGSL) } catch (t: Throwable) { log("forme AGSL refusée : $t"); null }
    private val path = Path()
    private val rect = RectF()
    private val secRect = RectF()
    private val union = RectF()
    /** Haut de la pilule (px) : d'habitude geo.top ; 0 quand elle doit couvrir l'anneau de la caméra avant. */
    var pt = -1f; private set
    var nextTop = -1
    /** Le prochain changement de forme rebondit davantage (activité qui revient dans le Dot). */
    var bouncyNext = false
    var pw = 0f; private set
    var ph = 0f; private set
    private var pr = 0f
    private var anim: ValueAnimator? = null
    private var current: View? = null

    // Contour (gris quand le Dot est actif, vert pour une authentification réussie)
    private var rim = 0x00FFFFFF
    private var rimAnim: ValueAnimator? = null

    // Bulle secondaire
    private var secView: View? = null
    private var secT = 0f          // 0 = dans la pilule, 1 = détachée
    private var secWobble = 0f
    private var secAnim: ValueAnimator? = null
    val secGap get() = 6f * density
    val hasSecondary get() = secView != null || secT > 0.001f

    // Verre liquide
    var glass = GlassSettings()
        set(v) { field = v; invalidate() }
    private val glassRenderer = GlassRenderer(density)
    private var backdrop: Bitmap? = null
    private val backdropRect = Rect()
    private val onScreen = IntArray(2)
    /** Opacité du voile noir posé sur le verre : 1 = pilule noire classique. */
    private var fill = 1f

    fun setBackdrop(bmp: Bitmap?, screenRect: Rect?) {
        backdrop = bmp
        if (screenRect != null) backdropRect.set(screenRect)
        invalidate()
    }

    /** Opacité du voile pour un état donné. */
    fun fillFor(idle: Boolean): Float = when {
        !glass.enabled -> 1f
        idle && !glass.glassWhenIdle -> 1f
        else -> 1f - glass.transparency / 100f * 0.92f
    }

    fun setFillNow(f: Float) { fill = f; invalidate() }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onShowPress(e: MotionEvent) {}
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (longFired) return true
            if (secView != null && secRect.contains(e.x, e.y)) c.onSecondaryTap() else c.onTap()
            return true
        }
        override fun onLongPress(e: MotionEvent) { pressOut(); c.onLongPress() }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vy) < abs(vx)) return false
            return false
        }
    })

    // Appui long plus court que celui d'Android (≈ 0,5 s) : 0,28 s, comme le Dynamic Island
    private var longFired = false
    private val longPress = Runnable { longFired = true; pressOut(); c.onLongPress() }

    init {
        setWillNotDraw(false)
        clipChildren = false
        gestures.setIsLongpressEnabled(false)
    }

    private fun top0(): Float = if (pt >= 0f) pt else geo.top.toFloat()

    fun snapTo(w: Int, h: Int, r: Float) {
        anim?.cancel()
        pt = geo.top.toFloat(); nextTop = -1
        pw = w.toFloat(); ph = h.toFloat(); pr = r
        invalidate()
    }

    /** Couleur du contour, en fondu. */
    fun setRim(color: Int) {
        if (color == rim) return
        rimAnim?.cancel()
        rimAnim = ValueAnimator.ofArgb(rim, color).apply {
            duration = 260
            addUpdateListener { rim = it.animatedValue as Int; invalidate() }
            start()
        }
    }

    /**
     * Change de taille avec un ressort. [motionBlur] : flou de mouvement pendant
     * les grands changements (déplier / replier), comme dans la vidéo.
     */
    fun morph(tw: Int, th: Int, tr: Float, tf: Float, content: View?, motionBlur: Boolean, onEnd: () -> Unit) {
        anim?.cancel()
        val sw = pw; val sh = ph; val sr = pr; val sf = fill
        val st = top0(); val tt = (if (nextTop >= 0) nextTop else geo.top).toFloat()

        // Transition de contenu façon HyperOS : l'ancien rétrécit et s'efface vite, le nouveau
        // grandit depuis un peu plus petit avec un léger rebond, pendant que la forme s'étire.
        // Flou de mouvement sur le contenu (HyperOS) : l'ancien se floute en partant, le nouveau arrive flou et se précise.
        val maxBlur = 9f * density
        // Changement de morceau : l'ancien glisse d'un côté, le nouveau arrive de l'autre (1 = suivant, -1 = précédent)
        val shift = trackShift * 16f * density; trackShift = 0
        current?.let { old ->
            old.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).translationX(-shift).setStartDelay(0).setDuration(if (shift != 0f) 200 else 130)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .setUpdateListener { a -> blurView(old, maxBlur * a.animatedFraction) }
                .withEndAction { removeView(old) }.start()
        }
        current = content
        content?.let { v ->
            v.alpha = 0f; v.scaleX = 0.94f; v.scaleY = 0.94f; v.translationX = shift
            blurView(v, maxBlur)
            addView(v, LayoutParams(tw, th, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = if (nextTop >= 0) nextTop else geo.top })
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).setStartDelay(if (shift != 0f) 90 else 40).setDuration(if (shift != 0f) 420 else 280)
                .setInterpolator(if (shift != 0f) Spring(7.0, 0.72) else android.view.animation.DecelerateInterpolator(1.4f))
                .setUpdateListener { a -> blurView(v, maxBlur * (1f - a.animatedFraction).let { it * it }) }
                .withEndAction { blurView(v, 0f) }.start()
        }

        // Pas de flou sur la forme : il transformait la pilule en gros flou noir au milieu de la transition
        val peak = 0f
        // Façon Dynamic Island : la largeur part avec un net rebond, la hauteur suit plus amortie,
        // ce qui donne l'étirement caractéristique de la forme.
        // retour d'une app : rebond franc (iOS) ; sinon le ressort habituel, plus sage
        val bouncy = bouncyNext; bouncyNext = false
        // un peu de rebond en plus partout (léger dépassement, une seule oscillation)
        val springW = if (bouncy) Spring(6.2, 0.52) else Spring(5.8, 0.68)
        val springH = if (bouncy) Spring(6.8, 0.6) else Spring(6.4, 0.78)
        c.boostRefresh(900)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 680
            interpolator = null
            addUpdateListener {
                val f = it.animatedFraction
                val tw2 = springW.getInterpolation(f); val th2 = springH.getInterpolation(f)
                pw = sw + (tw - sw) * tw2
                ph = sh + (th - sh) * th2
                pt = st + (tt - st) * th2
                pr = sr + (tr - sr) * th2
                fill = sf + (tf - sf) * f
                if (peak > 0f) {
                    val b = if (f < 0.5f) peak * sin(Math.PI * f / 0.5).toFloat() else 0f
                    setRenderEffect(if (b > 0.5f) RenderEffect.createBlurEffect(b, b, Shader.TileMode.DECAL) else null)
                }
                if (secView != null) layoutSecondary()
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: Animator) { cancelled = true; setRenderEffect(null) }
                override fun onAnimationEnd(a: Animator) {
                    setRenderEffect(null)
                    if (cancelled) return
                    pw = tw.toFloat(); ph = th.toFloat(); pr = tr; fill = tf; pt = tt
                    invalidate()
                    onEnd()
                }
            })
            start()
        }
    }

    // ------------------------------------------------ repli au doigt (glisser vers le haut sur le Dot déplié)
    private var dragFrom = FloatArray(3)
    private var dragTarget = FloatArray(3)
    var dragProgress = 0f; private set

    /** Faux : la forme grandit sous le doigt (ouverture d'une app) sans effacer le contenu. */
    var dragFade = true

    fun beginCollapseDrag(tw: Int, th: Int, tr: Float, fade: Boolean = true) {
        anim?.cancel()
        dragFade = fade
        dragFrom = floatArrayOf(pw, ph, pr)
        dragTarget = floatArrayOf(tw.toFloat(), th.toFloat(), tr)
        dragProgress = 0f
    }

    /** [p] 0 = déplié, 1 = replié : la forme suit le doigt, le contenu s'efface et se floute. */
    fun dragCollapse(p: Float) {
        dragProgress = p.coerceIn(0f, 1f)
        val e = dragProgress
        pw = dragFrom[0] + (dragTarget[0] - dragFrom[0]) * e
        ph = dragFrom[1] + (dragTarget[1] - dragFrom[1]) * e
        pr = dragFrom[2] + (dragTarget[2] - dragFrom[2]) * e
        current?.let { v ->
            if (dragFade) {
                v.alpha = (1f - e * 1.6f).coerceIn(0f, 1f)
                val s = 1f - 0.08f * e
                v.scaleX = s; v.scaleY = s
                blurView(v, 9f * density * e)
            } else {
                // le contenu reste lisible et descend avec la forme
                v.alpha = (1f - (e - 0.55f).coerceAtLeast(0f) * 2.2f).coerceIn(0f, 1f)
            }
        }
        if (secView != null) layoutSecondary()
        invalidate()
    }

    /** Relâché trop tôt : la forme revient en ressort. */
    fun cancelCollapseDrag() {
        val from = floatArrayOf(pw, ph, pr)
        val v = current
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            interpolator = Spring(7.4, 0.78)
            addUpdateListener {
                val t = it.animatedValue as Float
                pw = from[0] + (dragFrom[0] - from[0]) * t
                ph = from[1] + (dragFrom[1] - from[1]) * t
                pr = from[2] + (dragFrom[2] - from[2]) * t
                v?.let { c -> val a = it.animatedFraction; c.alpha = c.alpha + (1f - c.alpha) * a; c.scaleX = c.scaleX + (1f - c.scaleX) * a; c.scaleY = c.scaleX; blurView(c, 0f) }
                invalidate()
            }
            start()
        }
    }

    /** Prochain [morph] : transition de changement de morceau (1 suivant, -1 précédent, 0 aucune). */
    var trackShift = 0

    /** Petite pulsation de la forme (changement de morceau, lampe torche) : +[amount] puis retour en ressort. */
    fun nudge(amount: Float = 0.04f) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460
            addUpdateListener {
                val f = it.animatedFraction
                val k = (sin(f * Math.PI * 1.6) * exp(-4.0 * f)).toFloat()
                pivotX = width / 2f; pivotY = top0() + ph / 2f
                scaleX = 1f + amount * k; scaleY = 1f + amount * 1.3f * k
            }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) { scaleX = 1f; scaleY = 1f } })
            start()
        }
    }

    /** Rebond quand une app rentre dans le Dot : il gonfle d'un coup puis revient en oscillant (iOS). */
    fun gulp() {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620
            addUpdateListener {
                val f = it.animatedFraction
                // impulsion amortie : +12 % en largeur, +18 % en hauteur, deux petites oscillations
                val k = (sin(f * Math.PI * 2.2) * exp(-4.2 * f)).toFloat()
                pivotX = width / 2f; pivotY = top0() + ph / 2f
                scaleX = 1f + 0.12f * k; scaleY = 1f + 0.18f * k
            }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) { scaleX = 1f; scaleY = 1f } })
            start()
        }
    }

    /** Secousse horizontale de toute la pilule (échec, comme le Dynamic Island). */
    fun shake() {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 480
            addUpdateListener {
                val f = it.animatedFraction
                translationX = (sin(f * Math.PI * 6) * (1f - f) * 10f * density).toFloat()
            }
            start()
        }
    }

    // ------------------------------------------------ réaction à l'appui (iOS)
    private var pressAnim: ValueAnimator? = null
    private var press = 0f

    private fun applyPress() {
        pivotX = width / 2f; pivotY = top0() + ph / 2f
        // il « cherche » à s'étendre : surtout en largeur, un peu en hauteur
        scaleX = 1f + press * (if (c.canExpand()) 0.07f else 0.035f)
        scaleY = 1f + press * (if (c.canExpand()) 0.05f else 0.025f)
    }

    /** Doigt posé : le Dot gonfle lentement pendant que l'appui long se prépare. */
    private fun pressIn() {
        pressAnim?.cancel()
        pressAnim = ValueAnimator.ofFloat(press, 1f).apply {
            duration = if (c.canExpand()) 280 else 140
            interpolator = android.view.animation.DecelerateInterpolator(1.2f)
            addUpdateListener { press = it.animatedValue as Float; applyPress() }
            start()
        }
    }

    /** Doigt levé (ou geste reconnu) : retour en douceur avec un léger rebond. */
    private fun pressOut() {
        if (press == 0f && pressAnim?.isRunning != true) return
        pressAnim?.cancel()
        pressAnim = ValueAnimator.ofFloat(press, 0f).apply {
            duration = 380
            interpolator = Spring(6.0, 0.7)
            addUpdateListener { press = it.animatedValue as Float; applyPress() }
            start()
        }
    }

    private fun blurView(v: View, r: Float) {
        v.setRenderEffect(if (r > 0.4f) RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL) else null)
    }

    /**
     * Fait sortir (ou rentrer) la bulle secondaire du bout droit de la pilule :
     * elle s'étire, se détache, puis oscille avant de se stabiliser.
     */
    fun setSecondary(view: View?) {
        val showing = view != null
        if (view === secView) return
        secAnim?.cancel()
        secView?.let { old -> if (!showing) old.animate().alpha(0f).setDuration(120).withEndAction { removeView(old) }.start() else removeView(old) }
        if (view != null) {
            view.alpha = 0f
            addView(view, LayoutParams(1, 1, Gravity.TOP or Gravity.START))
            view.animate().alpha(1f).setStartDelay(220).setDuration(180).start()
        }
        secView = view
        val from = secT
        val to = if (showing) 1f else 0f
        secAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (showing) 720 else 380
            addUpdateListener {
                val f = it.animatedFraction
                if (showing) {
                    // sortie : glisse avec un léger dépassement, puis gigote une fois détachée
                    val e = (1.0 - exp(-6.5 * f) * cos(7.5 * f)).toFloat()
                    secT = from + (to - from) * e
                    secWobble = if (f > 0.25f) (0.14 * exp(-5.0 * (f - 0.25)) * sin(18.0 * (f - 0.25))).toFloat() else 0f
                } else {
                    secT = from + (to - from) * (f * f)
                    secWobble = 0f
                }
                layoutSecondary()
                invalidate()
            }
            start()
        }
    }

    /** Largeur supplémentaire de chaque côté nécessaire pour la bulle. */
    fun secondaryExtra(h: Float): Float = if (secView != null) secGap + h + 2f * density else 0f

    /** Zone occupée par la pilule et sa bulle (coordonnées de la fenêtre), pour la zone tactile. */
    var onShape: ((Rect) -> Unit)? = null
    private val shapeOut = Rect()

    private fun computeShapes() {
        rect.set((width - pw) / 2f, top0(), (width + pw) / 2f, top0() + ph)
        if (secT > 0.001f) {
            val r = ph / 2f
            val cx = rect.right - r + secT * (secGap + 2f * r)
            val cy = rect.centerY()
            val sx = r * (1f + secWobble); val sy = r * (1f - secWobble)
            secRect.set(cx - sx, cy - sy, cx + sx, cy + sy)
        } else secRect.setEmpty()
        union.set(rect); if (!secRect.isEmpty) union.union(secRect)
        val m = (4f * density).toInt()
        val l = union.left.toInt() - m; val t = union.top.toInt() - m
        val r = union.right.toInt() + m; val b = union.bottom.toInt() + m
        if (l != shapeOut.left || t != shapeOut.top || r != shapeOut.right || b != shapeOut.bottom) {
            shapeOut.set(l, t, r, b); onShape?.invoke(shapeOut)
        }
    }

    private fun layoutSecondary() {
        val v = secView ?: return
        computeShapes()
        val size = (ph * 0.8f).toInt().coerceAtLeast(1)
        val lp = v.layoutParams as LayoutParams
        if (lp.width != size) { lp.width = size; lp.height = size; v.layoutParams = lp }
        v.translationX = secRect.centerX() - size / 2f
        v.translationY = secRect.centerY() - size / 2f
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        layoutSecondary()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (pw <= 0f || ph <= 0f) return
        computeShapes()
        val r = min(pr, ph / 2f)
        path.reset()
        path.addRoundRect(rect, r, r, Path.Direction.CW)
        val secR = secRect.height() / 2f
        val k = 9f * density

        val bmp = backdrop
        var glassDrawn = false
        if (fill < 0.999f && bmp != null) {
            getLocationOnScreen(onScreen)
            glassDrawn = glassRenderer.draw(
                canvas, union, rect, r, if (secRect.isEmpty) null else secRect, secR, k,
                onScreen, bmp, backdropRect, glass
            )
        }
        // Sans capture (pas encore prête ou impossible), le verre reste sombre pour garder le texte lisible
        val fillAlpha = if (glassDrawn) fill else maxOf(fill, 0.78f)
        val sh = blob
        if (sh != null && canvas.isHardwareAccelerated && !secRect.isEmpty) {
            sh.setFloatUniform("s1", rect.centerX(), rect.centerY(), rect.width() / 2f, rect.height() / 2f)
            sh.setFloatUniform("r1", r)
            if (secRect.isEmpty) sh.setFloatUniform("s2", 0f, 0f, 0f, 0f)
            else sh.setFloatUniform("s2", secRect.centerX(), secRect.centerY(), secRect.width() / 2f, secRect.height() / 2f)
            sh.setFloatUniform("r2", min(secRect.width(), secRect.height()) / 2f)
            sh.setFloatUniform("k", k)
            sh.setFloatUniform("fillColor", 0f, 0f, 0f, fillAlpha)
            sh.setFloatUniform("rimColor", Color.red(rim) / 255f, Color.green(rim) / 255f, Color.blue(rim) / 255f, Color.alpha(rim) / 255f)
            sh.setFloatUniform("rimW", 1.2f * density)
            shapePaint.shader = sh
            canvas.drawRect(union.left - 2f, union.top - 2f, union.right + 2f, union.bottom + 2f, shapePaint)
        } else {
            paint.alpha = (fillAlpha * 255).toInt()
            canvas.drawPath(path, paint)
            if (!secRect.isEmpty) canvas.drawOval(secRect, paint)
            if (Color.alpha(rim) > 0) { rimPaint.color = rim; canvas.drawPath(path, rimPaint) }
        }

        // Contenu : la pilule découpe le sien ; la bulle a son propre pictogramme
        val sec = secView
        canvas.save()
        canvas.clipPath(path)
        for (i in 0 until childCount) {
            val ch = getChildAt(i)
            if (ch !== sec) drawChild(canvas, ch, drawingTime)
        }
        canvas.restore()
        if (sec != null && !secRect.isEmpty) drawChild(canvas, sec, drawingTime)
    }

    private var swipeY = 0f
    private var swipeX = 0f
    private var swiped = false
    private var collapsing = false
    private var panelDrag = false
    private var openDrag = false
    private var vt: android.view.VelocityTracker? = null

    /**
     * Les boutons du Dot déplié (lecture, suivant…) captent le toucher : sans ceci le Dot ne voyait
     * jamais le glissement. On prend la main dès que le doigt part franchement dans une direction.
     */
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeY = e.rawY; swipeX = e.rawX; swiped = false; panelDrag = false; openDrag = false
                vt?.recycle(); vt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.rawX - swipeX; val dy = e.rawY - swipeY
                val vertical = abs(dy) > slop * 1.5f && abs(dy) > abs(dx) * 1.2f
                val horizontal = abs(dx) > slop * 2.5f && abs(dx) > abs(dy) * 1.5f
                if (!swiped && (vertical || horizontal)) return true
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Toucher en dehors du Dot (fenêtre à l'écoute des touches extérieures) : il se réduit
        if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { c.onOutsideTouch(); return false }
        if (e.actionMasked == MotionEvent.ACTION_DOWN && !rect.contains(e.x, e.y) && !secRect.contains(e.x, e.y)) return false
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeY = e.rawY; swipeX = e.rawX; swiped = false; panelDrag = false; openDrag = false
                vt?.recycle(); vt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
                pressIn()
                longFired = false
                removeCallbacks(longPress); postDelayed(longPress, 280)
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dy = e.rawY - swipeY
                if (abs(dy) > slop || abs(e.rawX - swipeX) > slop) { pressOut(); removeCallbacks(longPress) }
                val dx = e.rawX - swipeX
                if (!swiped && abs(dy) > slop * 1.5f && abs(dy) > abs(dx) * 1.2f) {
                    swiped = true
                    if (dy > 0) { openDrag = c.openDragStart(); if (!openDrag) panelDrag = c.panelDragStart() }
                    else { collapsing = c.collapseDragStart(); swipeY = e.rawY }
                } else if (!swiped && abs(dx) > slop * 2.5f && abs(dx) > abs(dy) * 1.5f) {
                    swiped = true
                    c.onSwipeSide()
                }
                if (openDrag) { c.openDragMove(dy); return true }
                if (panelDrag) { c.panelDragMove(dy); return true }
                if (collapsing) { c.collapseDragMove(-(e.rawY - swipeY)); return true }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressOut(); removeCallbacks(longPress)
                vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                val dy = e.rawY - swipeY
                // Annulé avant d'avoir été reconnu, mais le doigt est bien descendu / monté
                if (!swiped && abs(dy) > slop && abs(dy) > abs(e.rawX - swipeX) * 1.2f) {
                    swiped = true
                    if (dy > 0) {
                        openDrag = c.openDragStart()
                        if (openDrag) c.openDragMove(dy) else { panelDrag = c.panelDragStart(); if (panelDrag) c.panelDragMove(dy) }
                    } else c.onSwipeUp()
                }
                if (openDrag) {
                    openDrag = false
                    c.openDragEnd(if (e.actionMasked == MotionEvent.ACTION_CANCEL) 0f else vy)
                    return true
                }
                if (collapsing) {
                    collapsing = false
                    c.collapseDragEnd(if (e.actionMasked == MotionEvent.ACTION_CANCEL) 0f else vy)
                    return true
                }
                if (panelDrag) {
                    panelDrag = false
                    c.panelDragEnd(if (e.actionMasked == MotionEvent.ACTION_CANCEL) maxOf(vy, 1200f) else vy)
                    return true
                }
            }
        }
        if (swiped) return true
        return gestures.onTouchEvent(e)
    }
}

/**
 * Quatre barres d'égaliseur, façon iOS. Elles suivent le son réel quand Android le permet (AudioLevels),
 * sinon elles animent seules. Chaque barre va du simple point à toute la hauteur, centrée,
 * et rejoint sa cible par un ressort vif avec un tout petit rebond, à 60 images/s.
 */
class EqView(ctx: Context, barColor: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = barColor }
    private val n = com.mirai.dynamicdot.audio.Bands.N
    private val level = FloatArray(n) { REST }
    private val speed = FloatArray(n)
    private val target = FloatArray(n) { REST }
    private val nextPick = LongArray(n)
    private val rnd = java.util.Random()
    private var lastFrame = 0L
    private var acquired = false

    var color: Int
        get() = paint.color
        set(v) { if (paint.color != v) { paint.color = v; invalidate() } }

    var playing = false
        set(v) { field = v; sync(); if (!v) postOnAnimation(frame); invalidate() }

    private val frame = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            val moving = step()
            invalidate()
            // 60 images/s : assez pour un mouvement net, sans suivre l'écran à 120 Hz pour 6 barres
            if (playing || moving) postOnAnimationDelayed(this, 14)
        }
    }

    private fun sync() {
        val want = playing && isAttachedToWindow
        if (want && !acquired) { acquired = true; AudioLevels.acquire(); removeCallbacks(frame); lastFrame = 0L; postOnAnimation(frame) }
        if (!want && acquired) { acquired = false; AudioLevels.release() }
    }

    /** @return vrai tant qu'une barre bouge encore (pour finir l'animation après une pause). */
    private fun step(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame).coerceIn(1, 50)) / 1000f
        lastFrame = now
        val live = if (playing) AudioLevels.bands() else null
        var moving = false
        for (i in 0 until n) {
            target[i] = when {
                !playing -> REST
                live != null && i < live.size -> MIN + (1f - MIN) * live[i]
                now >= nextPick[i] -> {
                    nextPick[i] = now + 180 + rnd.nextInt(260)
                    MIN + (1f - MIN) * rnd.nextFloat().let { it * 0.35f + it * it * 0.65f }
                }
                else -> target[i]
            }
            // ressort vif, à peine sous-amorti : la barre monte franchement, dépasse d'un rien (~3 %) et se pose
            val up = target[i] > level[i]
            // les aigus sont les plus nerveux, le « boum » le plus posé
            val edge = when (i) { n - 1 -> 1.2f; 1 -> 1f; else -> 1.08f }
            val stiff = (if (up) 380f else 170f) * edge
            val damp = 2f * kotlin.math.sqrt(stiff) * (if (up) 0.8f else 0.9f)
            speed[i] += (stiff * (target[i] - level[i]) - damp * speed[i]) * dt
            level[i] = (level[i] + speed[i] * dt).coerceIn(0f, 1.12f)
            if (kotlin.math.abs(speed[i]) > 0.01f || kotlin.math.abs(target[i] - level[i]) > 0.005f) moving = true
        }
        return moving
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); sync() }
    override fun onDetachedFromWindow() { if (acquired) { acquired = false; AudioLevels.release() }; removeCallbacks(frame); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        // barres fines, espacées d'un peu plus que leur largeur (comme sur l'iPhone)
        val bw = width / (n + (n - 1) * GAP)
        for (i in 0 until n) {
            val bh = (height * level[i]).coerceIn(bw, height.toFloat())
            val x = i * bw * (1f + GAP)
            val top = (height - bh) / 2f
            canvas.drawRoundRect(x, top, x + bw, top + bh, bw / 2f, bw / 2f, paint)
        }
    }

    private companion object {
        /** Hauteur la plus basse en lecture (presque un point) et au repos (en pause). */
        const val MIN = 0.12f
        const val REST = 0.3f
        /** Écart entre deux barres, en largeurs de barre. */
        const val GAP = 1.6f
    }
}

/** Pictogrammes dessinés au trait : pas de ressources à charger dans SystemUI. */
class Glyph(private val kind: Kind, glyphColor: Int) : Drawable() {
    enum class Kind { PLAY, PAUSE, NEXT, PREV, PHONE, HANG_UP, TIMER, LOCK, SEND, REPLY, HEADPHONES, BELL, BELL_OFF, VIBRATE, REC, ARROW, ANC, TRANSPARENCY, ADAPTIVE, NOISE_OFF, HEART, HEART_FILLED, SPEAKER }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = glyphColor
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(c: Canvas) {
        val b = bounds
        val s = min(b.width(), b.height()).toFloat()
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        when (kind) {
            Kind.PLAY -> {
                p.style = Paint.Style.FILL
                c.drawPath(Path().apply {
                    moveTo(cx - s * .24f, cy - s * .32f)
                    lineTo(cx + s * .34f, cy)
                    lineTo(cx - s * .24f, cy + s * .32f)
                    close()
                }, p)
            }
            Kind.PAUSE -> {
                p.style = Paint.Style.FILL
                val w = s * .18f; val h = s * .62f
                c.drawRoundRect(cx - s * .26f, cy - h / 2, cx - s * .26f + w, cy + h / 2, w / 3, w / 3, p)
                c.drawRoundRect(cx + s * .08f, cy - h / 2, cx + s * .08f + w, cy + h / 2, w / 3, w / 3, p)
            }
            Kind.NEXT, Kind.PREV -> {
                p.style = Paint.Style.FILL
                c.save()
                if (kind == Kind.PREV) c.scale(-1f, 1f, cx, cy)
                c.drawPath(Path().apply {
                    moveTo(cx - s * .3f, cy - s * .28f)
                    lineTo(cx + s * .16f, cy)
                    lineTo(cx - s * .3f, cy + s * .28f)
                    close()
                }, p)
                c.drawRoundRect(cx + s * .18f, cy - s * .28f, cx + s * .3f, cy + s * .28f, s * .04f, s * .04f, p)
                c.restore()
            }
            Kind.PHONE, Kind.HANG_UP -> {
                // Combiné : un arc épais et deux bouts arrondis (écouteur, micro).
                // Décroché : arc en bas à gauche, en diagonale. Raccroché : à plat, arc vers le haut.
                c.save()
                c.rotate(if (kind == Kind.HANG_UP) 90f else -45f, cx, cy)
                val r = s * .3f
                val ox = cx + s * .08f // le combiné bombe vers l'extérieur de l'arc
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .14f
                c.drawArc(ox - r, cy - r, ox + r, cy + r, 125f, 110f, false, p)
                p.style = Paint.Style.FILL
                for (deg in doubleArrayOf(125.0, 235.0)) {
                    val a = Math.toRadians(deg)
                    val ex = ox + (r * cos(a)).toFloat()
                    val ey = cy + (r * sin(a)).toFloat()
                    c.save()
                    c.rotate(deg.toFloat() + 90f, ex, ey)
                    c.drawRoundRect(ex - s * .17f, ey - s * .09f, ex + s * .17f, ey + s * .09f, s * .08f, s * .08f, p)
                    c.restore()
                }
                c.restore()
            }
            Kind.TIMER -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .11f
                val r = s * .32f
                c.drawCircle(cx, cy + s * .05f, r, p)
                c.drawLine(cx, cy + s * .05f, cx, cy - s * .12f, p)
                c.drawLine(cx - s * .1f, cy - s * .4f, cx + s * .1f, cy - s * .4f, p)
            }
            Kind.LOCK -> {
                // anse
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .11f
                c.drawArc(cx - s * .2f, cy - s * .42f, cx + s * .2f, cy + s * .02f, 180f, 180f, false, p)
                c.drawLine(cx - s * .2f, cy - s * .2f, cx - s * .2f, cy - s * .02f, p)
                c.drawLine(cx + s * .2f, cy - s * .2f, cx + s * .2f, cy - s * .02f, p)
                // corps
                p.style = Paint.Style.FILL
                c.drawRoundRect(cx - s * .32f, cy - s * .04f, cx + s * .32f, cy + s * .42f, s * .08f, s * .08f, p)
            }
            Kind.SEND -> {
                // flèche vers le haut (envoyer)
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .12f
                c.drawLine(cx, cy + s * .3f, cx, cy - s * .28f, p)
                c.drawLine(cx - s * .24f, cy - s * .05f, cx, cy - s * .3f, p)
                c.drawLine(cx + s * .24f, cy - s * .05f, cx, cy - s * .3f, p)
            }
            Kind.REPLY -> {
                // flèche de réponse : crochet vers la gauche
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .1f
                c.drawPath(Path().apply {
                    moveTo(cx + s * .32f, cy + s * .26f)
                    cubicTo(cx + s * .32f, cy - s * .08f, cx + s * .1f, cy - s * .12f, cx - s * .3f, cy - s * .12f)
                }, p)
                c.drawLine(cx - s * .3f, cy - s * .12f, cx - s * .08f, cy - s * .34f, p)
                c.drawLine(cx - s * .3f, cy - s * .12f, cx - s * .08f, cy + s * .1f, p)
            }
            Kind.HEADPHONES -> {
                // arceau et deux oreillettes
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .1f
                c.drawArc(cx - s * .32f, cy - s * .36f, cx + s * .32f, cy + s * .28f, 180f, 180f, false, p)
                c.drawLine(cx - s * .32f, cy - s * .04f, cx - s * .32f, cy + s * .08f, p)
                c.drawLine(cx + s * .32f, cy - s * .04f, cx + s * .32f, cy + s * .08f, p)
                p.style = Paint.Style.FILL
                c.drawRoundRect(cx - s * .4f, cy + s * .02f, cx - s * .18f, cy + s * .38f, s * .08f, s * .08f, p)
                c.drawRoundRect(cx + s * .18f, cy + s * .02f, cx + s * .4f, cy + s * .38f, s * .08f, s * .08f, p)
            }
            Kind.BELL, Kind.BELL_OFF -> {
                p.style = Paint.Style.FILL
                c.drawPath(Path().apply {
                    moveTo(cx - s * .3f, cy + s * .2f)
                    cubicTo(cx - s * .22f, cy + s * .08f, cx - s * .24f, cy - s * .04f, cx - s * .24f, cy - s * .1f)
                    cubicTo(cx - s * .24f, cy - s * .3f, cx - s * .12f, cy - s * .38f, cx, cy - s * .38f)
                    cubicTo(cx + s * .12f, cy - s * .38f, cx + s * .24f, cy - s * .3f, cx + s * .24f, cy - s * .1f)
                    cubicTo(cx + s * .24f, cy - s * .04f, cx + s * .22f, cy + s * .08f, cx + s * .3f, cy + s * .2f)
                    close()
                }, p)
                c.drawCircle(cx, cy + s * .3f, s * .08f, p)
                if (kind == Kind.BELL_OFF) {
                    // barre en travers, détourée par un trait noir
                    p.style = Paint.Style.STROKE
                    val col = p.color
                    p.color = Color.BLACK; p.strokeWidth = s * .2f
                    c.drawLine(cx - s * .38f, cy - s * .4f, cx + s * .38f, cy + s * .4f, p)
                    p.color = col; p.strokeWidth = s * .09f
                    c.drawLine(cx - s * .38f, cy - s * .4f, cx + s * .38f, cy + s * .4f, p)
                }
            }
            Kind.VIBRATE -> {
                // téléphone et ondes de chaque côté
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .09f
                c.drawRoundRect(cx - s * .14f, cy - s * .32f, cx + s * .14f, cy + s * .32f, s * .06f, s * .06f, p)
                c.drawLine(cx - s * .28f, cy - s * .14f, cx - s * .28f, cy + s * .14f, p)
                c.drawLine(cx + s * .28f, cy - s * .14f, cx + s * .28f, cy + s * .14f, p)
                c.drawLine(cx - s * .4f, cy - s * .06f, cx - s * .4f, cy + s * .06f, p)
                c.drawLine(cx + s * .4f, cy - s * .06f, cx + s * .4f, cy + s * .06f, p)
            }
            Kind.REC -> {
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy, s * .24f, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .07f
                c.drawCircle(cx, cy, s * .38f, p)
            }
            Kind.ANC, Kind.TRANSPARENCY, Kind.ADAPTIVE, Kind.NOISE_OFF -> {
                // tête au centre, et ce qui l'entoure selon le mode
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy, s * .16f, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .08f
                when (kind) {
                    Kind.ANC -> { p.strokeWidth = s * .13f; c.drawCircle(cx, cy, s * .34f, p) }          // bouclier plein
                    Kind.TRANSPARENCY -> {                                                              // ondes qui passent
                        for (i in 0 until 8) {
                            val a = Math.toRadians(i * 45.0)
                            c.drawLine(cx + (s * .28f * cos(a)).toFloat(), cy + (s * .28f * sin(a)).toFloat(),
                                cx + (s * .4f * cos(a)).toFloat(), cy + (s * .4f * sin(a)).toFloat(), p)
                        }
                    }
                    Kind.ADAPTIVE -> {                                                                  // moitié pleine, moitié ondes
                        p.strokeWidth = s * .13f
                        c.drawArc(cx - s * .34f, cy - s * .34f, cx + s * .34f, cy + s * .34f, 90f, 180f, false, p)
                        p.strokeWidth = s * .08f
                        for (i in -1..1) {
                            val a = Math.toRadians(i * 45.0)
                            c.drawLine(cx + (s * .28f * cos(a)).toFloat(), cy + (s * .28f * sin(a)).toFloat(),
                                cx + (s * .4f * cos(a)).toFloat(), cy + (s * .4f * sin(a)).toFloat(), p)
                        }
                    }
                    else -> c.drawCircle(cx, cy, s * .34f, p)                                           // désactivé : simple contour
                }
            }
            Kind.HEART, Kind.HEART_FILLED -> {
                p.style = if (kind == Kind.HEART_FILLED) Paint.Style.FILL else Paint.Style.STROKE
                p.strokeWidth = s * .09f
                c.drawPath(Path().apply {
                    moveTo(cx, cy + s * .32f)
                    cubicTo(cx - s * .5f, cy - s * .02f, cx - s * .3f, cy - s * .44f, cx, cy - s * .18f)
                    cubicTo(cx + s * .3f, cy - s * .44f, cx + s * .5f, cy - s * .02f, cx, cy + s * .32f)
                    close()
                }, p)
            }
            Kind.SPEAKER -> {
                // haut-parleur et deux ondes (sortie audio)
                p.style = Paint.Style.FILL
                c.drawPath(Path().apply {
                    moveTo(cx - s * .36f, cy - s * .1f); lineTo(cx - s * .2f, cy - s * .1f); lineTo(cx, cy - s * .3f)
                    lineTo(cx, cy + s * .3f); lineTo(cx - s * .2f, cy + s * .1f); lineTo(cx - s * .36f, cy + s * .1f); close()
                }, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * .08f
                c.drawArc(cx - s * .1f, cy - s * .16f, cx + s * .22f, cy + s * .16f, -50f, 100f, false, p)
                c.drawArc(cx - s * .16f, cy - s * .3f, cx + s * .38f, cy + s * .3f, -50f, 100f, false, p)
            }
            Kind.ARROW -> {
                // flèche de direction (tout droit)
                p.style = Paint.Style.FILL
                c.drawPath(Path().apply {
                    moveTo(cx, cy - s * .4f)
                    lineTo(cx + s * .3f, cy - s * .06f)
                    lineTo(cx + s * .1f, cy - s * .06f)
                    lineTo(cx + s * .1f, cy + s * .38f)
                    lineTo(cx - s * .1f, cy + s * .38f)
                    lineTo(cx - s * .1f, cy - s * .06f)
                    lineTo(cx - s * .3f, cy - s * .06f)
                    close()
                }, p)
            }
        }
    }

    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * Déverrouillage, d'après la vidéo MirAi : visage entouré d'arcs qui tournent (scan),
 * cercle de chargement, puis coche verte qui se trace.
 */
class AuthView(ctx: Context) : View(ctx) {
    enum class Phase { SCAN, LOAD, OK, FAIL }

    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val check = Path()
    private val measure = android.graphics.PathMeasure()
    private val seg = Path()
    private var t = 0f          // temps qui tourne (s)
    private var okT = 0f        // progression de la coche
    private var failT = 1f      // secousse d'échec (0 → 1)
    private var last = 0L
    private val ticker = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000; repeatCount = ValueAnimator.INFINITE; interpolator = null
        addUpdateListener {
            val now = android.os.SystemClock.uptimeMillis()
            if (last > 0) t += (now - last) / 1000f / animScale()
            last = now
            invalidate()
        }
    }

    var phase = Phase.SCAN
        set(v) {
            if (field == v) return
            field = v
            if (v == Phase.FAIL) {
                failT = 0f
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 520
                    addUpdateListener { failT = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
            if (v == Phase.OK) {
                okT = 0f
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 320
                    addUpdateListener { okT = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
            invalidate()
        }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); ticker.start() }
    override fun onDetachedFromWindow() { ticker.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        when (phase) {
            Phase.FAIL -> {
                // visage qui secoue la tête (non), en rouge, comme le Face ID d'iOS quand il échoue
                val shake = (sin(failT * Math.PI * 6) * (1f - failT) * s * 0.14f).toFloat()
                c.save(); c.translate(shake, 0f)
                p.color = Palette.RED
                p.strokeWidth = s * 0.07f
                val fr = s * 0.26f
                c.drawCircle(cx, cy, fr, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx - fr * 0.36f, cy - fr * 0.18f, s * 0.035f, p)
                c.drawCircle(cx + fr * 0.36f, cy - fr * 0.18f, s * 0.035f, p)
                p.style = Paint.Style.STROKE
                c.drawLine(cx - fr * 0.38f, cy + fr * 0.42f, cx + fr * 0.38f, cy + fr * 0.42f, p)
                c.restore()
            }
            Phase.SCAN -> {
                p.color = Palette.WHITE
                // visage
                p.strokeWidth = s * 0.07f
                val fr = s * 0.24f
                c.drawCircle(cx, cy, fr, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx - fr * 0.36f, cy - fr * 0.18f, s * 0.035f, p)
                c.drawCircle(cx + fr * 0.36f, cy - fr * 0.18f, s * 0.035f, p)
                p.style = Paint.Style.STROKE
                c.drawArc(cx - fr * 0.5f, cy - fr * 0.3f, cx + fr * 0.5f, cy + fr * 0.55f, 25f, 130f, false, p)
                // arcs de scan qui tournent autour
                p.strokeWidth = s * 0.06f
                val rr = s * 0.4f
                val a = t * 300f
                c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, a, 70f, false, p)
                p.alpha = 140
                c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, a + 180f, 45f, false, p)
                p.alpha = 255
            }
            Phase.LOAD -> {
                p.strokeWidth = s * 0.08f
                val rr = s * 0.36f
                p.color = 0x33FFFFFF
                c.drawCircle(cx, cy, rr, p)
                p.color = Palette.WHITE
                c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, t * 420f, 90f, false, p)
            }
            Phase.OK -> {
                p.color = Palette.GREEN
                p.strokeWidth = s * 0.07f
                val rr = s * 0.38f
                c.drawCircle(cx, cy, rr, p)
                check.reset()
                check.moveTo(cx - rr * 0.45f, cy + rr * 0.02f)
                check.lineTo(cx - rr * 0.1f, cy + rr * 0.36f)
                check.lineTo(cx + rr * 0.5f, cy - rr * 0.34f)
                measure.setPath(check, false)
                seg.reset()
                measure.getSegment(0f, measure.length * okT, seg, true)
                p.strokeWidth = s * 0.08f
                c.drawPath(seg, p)
            }
        }
    }
}

/** Barre de progression fine (piste grise, partie lue blanche), rafraîchie 4 fois par seconde. */
class ProgressLine(ctx: Context, private val progress: () -> Float) : View(ctx) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4DFFFFFF }
    private val done = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.WHITE }
    var color: Int
        get() = done.color
        set(v) { done.color = v; invalidate() }
    private val tick = object : Runnable {
        override fun run() { invalidate(); postDelayed(this, 250) }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val r = h / 2f
        c.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, track)
        val w = width * progress().coerceIn(0f, 1f)
        if (w > 0.5f) c.drawRoundRect(0f, 0f, maxOf(w, h), h, r, r, done)
    }
}


/**
 * Cadenas du Dot : fermé tant que l'écran est verrouillé ; [open] l'anime comme sur iOS
 * (l'anse se soulève et pivote) quand le téléphone se déverrouille.
 */
class LockView(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt(); strokeCap = Paint.Cap.ROUND }
    private var t = 0f

    fun setOpen() { t = 1f; invalidate() }

    fun open(onEnd: (() -> Unit)? = null) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            interpolator = Spring(7.0, 0.7)
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) { onEnd?.invoke() } })
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        // corps
        p.style = Paint.Style.FILL
        c.drawRoundRect(cx - s * .34f, cy - s * .02f, cx + s * .34f, cy + s * .44f, s * .09f, s * .09f, p)
        // anse : se soulève et pivote autour de sa jambe droite
        c.save()
        c.translate(0f, -s * .14f * t)
        c.rotate(-28f * t, cx + s * .2f, cy - s * .02f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = s * .12f
        c.drawArc(cx - s * .2f, cy - s * .42f, cx + s * .2f, cy + s * .02f, 180f, 180f, false, p)
        c.drawLine(cx + s * .2f, cy - s * .2f, cx + s * .2f, cy - s * .02f, p)
        c.drawLine(cx - s * .2f, cy - s * .2f, cx - s * .2f, cy - s * .02f * (1f - t), p)
        c.restore()
    }
}

/**
 * Pile du Dot. Branchée : elle se remplit jusqu'au niveau en vert et un éclair apparaît.
 * Retirée : le niveau en blanc, l'éclair s'éteint. Faible : rouge, qui pulse deux fois.
 */
class BatteryView(ctx: Context, private val info: ChargeInfo) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
    private val bolt = Path()
    private val body = RectF()
    private var fill = if (info.kind == ChargeInfo.Kind.PLUGGED) 0f else info.level / 100f
    private var boltT = if (info.kind == ChargeInfo.Kind.UNPLUGGED) 1f else 0f
    private var pulse = 1f
    private val anims = ArrayList<ValueAnimator>()

    private val color = when (info.kind) {
        ChargeInfo.Kind.PLUGGED -> Palette.GREEN
        ChargeInfo.Kind.LOW -> Palette.RED
        ChargeInfo.Kind.UNPLUGGED -> Palette.WHITE
    }

    private fun anim(ms: Long, delay: Long, interp: TimeInterpolator?, f: (Float) -> Unit) =
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; startDelay = delay; interp?.let { interpolator = it }
            addUpdateListener { f(it.animatedValue as Float); invalidate() }
            anims += this
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val target = info.level / 100f
        when (info.kind) {
            ChargeInfo.Kind.PLUGGED -> {
                anim(900, 120, android.view.animation.DecelerateInterpolator(2f)) { fill = target * it }.start()
                anim(420, 260, Spring(9.0, 0.5)) { boltT = it }.start()
            }
            ChargeInfo.Kind.UNPLUGGED -> anim(380, 200, null) { boltT = 1f - it }.start()
            ChargeInfo.Kind.LOW -> anim(1400, 200, null) { pulse = 0.55f + 0.45f * cos(it * Math.PI * 4).toFloat().let { c -> (c + 1f) / 2f } }.start()
        }
    }

    override fun onDetachedFromWindow() { anims.forEach { it.cancel() }; anims.clear(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val nub = w * 0.08f
        val sw = 1.3f * d
        body.set(sw / 2, sw / 2, w - nub - sw, h - sw / 2)
        val r = h * 0.3f
        // contour gris discret + embout
        p.style = Paint.Style.STROKE; p.strokeWidth = sw; p.color = 0x8CFFFFFF.toInt()
        c.drawRoundRect(body, r, r, p)
        p.style = Paint.Style.FILL
        c.drawRoundRect(w - nub - sw * 0.6f, h * 0.33f, w, h * 0.67f, nub * 0.5f, nub * 0.5f, p)
        // niveau
        val inset = sw + 1.1f * d
        val fw = (body.width() - 2 * (inset - sw / 2)) * fill.coerceIn(0f, 1f)
        if (fw > 0.5f) {
            p.color = color
            p.alpha = (255 * pulse).toInt()
            val ir = (r - inset / 2).coerceAtLeast(1f)
            c.drawRoundRect(body.left + inset - sw / 2, body.top + inset - sw / 2, body.left + inset - sw / 2 + fw, body.bottom - inset + sw / 2, ir, ir, p)
            p.alpha = 255
        }
        // éclair au centre de la pile (contour noir pour rester lisible sur le vert)
        if (boltT > 0.01f) {
            val cx = body.centerX(); val cy = body.centerY(); val s = h * 0.62f * boltT
            bolt.reset()
            bolt.moveTo(cx + s * 0.12f, cy - s * 0.62f)
            bolt.lineTo(cx - s * 0.36f, cy + s * 0.08f)
            bolt.lineTo(cx - s * 0.02f, cy + s * 0.08f)
            bolt.lineTo(cx - s * 0.12f, cy + s * 0.62f)
            bolt.lineTo(cx + s * 0.36f, cy - s * 0.08f)
            bolt.lineTo(cx + s * 0.02f, cy - s * 0.08f)
            bolt.close()
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * d; p.color = Palette.PILL
            c.drawPath(bolt, p)
            p.style = Paint.Style.FILL; p.color = Palette.WHITE; p.alpha = (255 * boltT.coerceAtMost(1f)).toInt()
            c.drawPath(bolt, p)
            p.alpha = 255
        }
    }
}

/**
 * Lampe torche, façon iOS : une petite lampe dont le faisceau s'ouvre en éventail (allumée)
 * ou se replie et s'éteint (éteinte).
 */
class TorchView(ctx: Context, private val on: Boolean) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private var beam = if (on) 0f else 1f

    init {
        ValueAnimator.ofFloat(beam, if (on) 1f else 0f).apply {
            startDelay = 120; duration = if (on) 620 else 360
            interpolator = if (on) Spring(8.0, 0.62) else android.view.animation.AccelerateInterpolator(1.5f)
            addUpdateListener { beam = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        c.save()
        c.rotate(-35f, cx, cy)
        // faisceau : éventail chaud au-dessus de la tête de la lampe
        val headY = cy - s * .16f
        if (beam > 0.01f) {
            val b = beam.coerceAtLeast(0f)
            glow.shader = RadialGradient(cx, headY, s * .62f * b.coerceAtMost(1.1f),
                intArrayOf(Color.argb((200 * b.coerceAtMost(1f)).toInt(), 255, 236, 170), Color.argb(0, 255, 214, 120)), null, Shader.TileMode.CLAMP)
            c.drawPath(Path().apply {
                moveTo(cx - s * .12f, headY)
                lineTo(cx - s * .38f * b, headY - s * .52f * b)
                quadTo(cx, headY - s * .66f * b, cx + s * .38f * b, headY - s * .52f * b)
                lineTo(cx + s * .12f, headY)
                close()
            }, glow)
        }
        // corps de la lampe
        val col = if (on) Color.rgb(255, 214, 10) else Color.WHITE
        p.color = col
        p.style = Paint.Style.FILL
        c.drawPath(Path().apply {           // tête évasée
            moveTo(cx - s * .17f, headY)
            lineTo(cx + s * .17f, headY)
            lineTo(cx + s * .1f, headY + s * .14f)
            lineTo(cx - s * .1f, headY + s * .14f)
            close()
        }, p)
        c.drawRoundRect(cx - s * .1f, headY + s * .17f, cx + s * .1f, cy + s * .42f, s * .04f, s * .04f, p)
        p.color = Color.BLACK
        c.drawCircle(cx, cy + s * .14f, s * .035f, p)
        c.restore()
    }
}


/** Anneau de batterie (fenêtre du boîtier des AirPods) : vert en charge, rouge sous 20 %. */
class BatteryRing(ctx: Context, private val level: Int, private val charging: Boolean) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }
    private var shown = 0f

    init {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700; startDelay = 120; interpolator = Spring(7.0, 0.85)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val sw = s * .09f
        val r = s / 2f - sw
        val cx = width / 2f; val cy = height / 2f
        p.strokeWidth = sw
        p.color = 0x33FFFFFF
        c.drawCircle(cx, cy, r, p)
        if (level >= 0) {
            p.color = when { charging -> Palette.GREEN; level <= 20 -> Palette.RED; else -> Palette.WHITE }
            c.drawArc(cx - r, cy - r, cx + r, cy + r, -90f, 360f * level / 100f * shown.coerceAtMost(1.05f), false, p)
        }
        t.textSize = s * .24f
        c.drawText(if (level >= 0) "$level" else "—", cx, cy + t.textSize * .36f, t)
    }
}
