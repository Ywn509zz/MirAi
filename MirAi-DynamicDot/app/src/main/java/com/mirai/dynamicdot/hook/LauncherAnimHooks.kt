package com.mirai.dynamicdot.hook

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.os.SystemClock
import com.mirai.dynamicdot.dot.log
import com.mirai.dynamicdot.dot.dlog
import com.mirai.dynamicdot.glass.Dbg
import com.mirai.dynamicdot.glass.GlassSettings
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Animations d'ouverture et de fermeture des apps, dans le launcher (Trebuchet/Launcher3 Quickstep).
 *
 * Elles n'appartiennent ni à SystemUI ni à system_server : c'est le launcher qui anime la fenêtre
 * de l'app depuis l'icône (QuickstepTransitionManager) et la ramène à l'icône (RectFSpringAnim).
 * On ne remplace rien : on règle le ressort, les courbes et les durées de ce que le launcher fait déjà.
 * Si une classe manque, ou si le réglage est coupé, le launcher garde ses animations d'origine.
 */
object LauncherAnimHooks {

    private const val QTM = "com.android.launcher3.QuickstepTransitionManager"
    private const val RECT_SPRING = "com.android.quickstep.util.RectFSpringAnim"

    @Volatile private var cfg = GlassSettings()
    /** Réglages lus au moins une fois. */
    @Volatile private var loaded = false
    @Volatile private var lastFetch = 0L
    /** Contexte de l'application (et non l'activité du launcher, qu'un champ statique retenait). */
    private var appCtx: Context? = null
    private var observeTried = false
    private var observing = false

    /**
     * Réglages : la valeur en cache sert tout de suite ; ils sont lus une fois (hors du fil principal), puis relus
     * quand l'app les enregistre (GlassSettings.save prévient par notifyChange, comme pour SystemUI).
     * Avant, chaque animation espacée de plus de 4 s relançait une requête, qui redémarrait l'app MirAi si elle
     * avait été tuée. Tant que la lecture échoue, ou si l'écoute est impossible, on garde l'ancien rythme
     * (un essai au plus toutes les 4 s).
     */
    private fun refresh(c: Context?) {
        val ctx = appCtx ?: c?.let { it.applicationContext ?: it }?.also { appCtx = it } ?: return
        if (!observeTried) {
            observeTried = true
            observing = try {
                ctx.contentResolver.registerContentObserver(GlassSettings.URI, false, object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) { fetch(ctx) }
                })
                true
            } catch (_: Throwable) { false }
        }
        if (loaded && observing) return
        val now = SystemClock.uptimeMillis()
        if (now - lastFetch < 4000) return
        lastFetch = now
        fetch(ctx)
    }

    private fun fetch(ctx: Context) {
        Thread { try { GlassSettings.queryOrNull(ctx)?.let { cfg = it; loaded = true } } catch (_: Throwable) {} }.start()
    }

    fun install(cl: ClassLoader) {
        val qtm = XposedHelpers.findClass(QTM, cl)

        // Courbes d'ouverture : celles du launcher sont remplacées par un ressort HyperOS
        XposedBridge.hookAllConstructors(qtm, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                refresh(p.args.getOrNull(0) as? Context)
                applyInterpolators(p.thisObject)
            }
        })
        XposedBridge.hookAllMethods(qtm, "getOpeningWindowAnimators", object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                refresh(contextOf(p.thisObject))
                dlog("animations d'apps : getOpeningWindowAnimators appAnim=${cfg.appAnim} vitesse=${cfg.appAnimSpeed} rebond=${cfg.appAnimBounce}")
                if (cfg.appAnim) applyInterpolators(p.thisObject)
            }

            override fun afterHookedMethod(p: MethodHookParam) {
                if (!cfg.appAnim) return
                (p.result as? Animator)?.let { scaleDurations(it, 1f / speed() * BASE_OPEN) }
                dlog("animations d'apps : ouverture réglée (${(1f / speed() * BASE_OPEN).toInt()} ms, vitesse ${cfg.appAnimSpeed} %)")
            }
        })

        // Diagnostic : quelles méthodes d'animation le launcher appelle réellement quand on ouvre ou ferme une app.
        // Posé seulement si le journal de mise au point est actif au démarrage du launcher (setprop debug.mirai.log 1).
        if (Dbg.on("debug.mirai.log")) for (name in listOf("getActivityLaunchOptions", "composeIconLaunchAnimator", "composeRecentsLaunchAnimator",
            "composeWidgetLaunchAnimator", "createWallpaperOpenRunner", "createWallpaperOpenAnimations",
            "getClosingWindowAnimators", "getFallbackClosingWindowAnimators", "getLauncherContentAnimator")) {
            try {
                XposedBridge.hookAllMethods(qtm, name, object : XC_MethodHook() {
                    override fun beforeHookedMethod(p: MethodHookParam) { dlog("launcher: $name appelé") }
                })
            } catch (_: Throwable) {}
        }

        // Fermeture : ressort du rectangle de la fenêtre qui revient vers l'icône
        val rect = XposedHelpers.findClass(RECT_SPRING, cl)
        XposedBridge.hookAllConstructors(rect, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                refresh(null)
                val c = p.args.getOrNull(0) ?: return
                if (!cfg.appAnim) return
                try {
                    val k = STIFFNESS * speed() * speed()
                    val z = dampingRatio()
                    XposedHelpers.setFloatField(c, "stiffnessX", k)
                    XposedHelpers.setFloatField(c, "stiffnessY", k)
                    XposedHelpers.setFloatField(c, "rectStiffness", k * 1.15f)
                    XposedHelpers.setFloatField(c, "dampingX", z)
                    XposedHelpers.setFloatField(c, "dampingY", z)
                    dlog("animations d'apps : fermeture réglée (raideur ${k.toInt()}, amortissement ${"%.2f".format(z)})")
                } catch (t: Throwable) { log("animations d'apps : ressort de fermeture inchangé ($t)") }
            }
        })
        log("animations d'apps : launcher accroché")
    }

    // ---------------------------------------------------------------- réglages → paramètres

    /** 0,5 à 2 : plus c'est grand, plus c'est rapide. */
    private fun speed() = (cfg.appAnimSpeed / 100f).coerceIn(0.5f, 2f)

    /** Rebond 0–100 → amortissement du ressort de fermeture (0,92 presque sans rebond, 0,62 net). */
    private fun dampingRatio() = (0.95f - cfg.appAnimBounce / 100f * 0.36f).coerceIn(0.50f, 0.95f)

    private fun contextOf(qtm: Any): Context? = try {
        XposedHelpers.getObjectField(qtm, "mLauncher") as? Context
    } catch (t: Throwable) { null }

    private fun applyInterpolators(qtm: Any) {
        if (!cfg.appAnim) return
        try {
            // Position et taille : ressort quasi critique ; l'axe X un peu plus vif, comme sur HyperOS
            val z = (1f - cfg.appAnimBounce / 100f * 0.10f).toDouble()
            // Longue traîne douce (arrivée lente) : la fenêtre part vite de l'icône puis s'installe lentement
            XposedHelpers.setObjectField(qtm, "mOpeningInterpolator", HyperSpring(z, 6.2))
            XposedHelpers.setObjectField(qtm, "mOpeningXInterpolator", HyperSpring(z, 7.6))
        } catch (t: Throwable) { log("animations d'apps : courbes d'ouverture inchangées ($t)") }
    }

    /** Durée de base de l'ouverture (ms) : le launcher d'origine utilise 500. */
    private const val BASE_OPEN = 330f
    /** Raideur de base de la fermeture : plus ferme que celle d'origine, pour un retour vif. */
    private const val STIFFNESS = 700f

    private fun scaleDurations(a: Animator, target: Float) {
        when (a) {
            is AnimatorSet -> a.childAnimations.forEach { scaleDurations(it, target) }
            is ValueAnimator -> {
                val d = a.duration
                // Seule la durée principale (~500 ms) est recalée ; les petits fondus gardent leur rythme relatif
                if (d >= 300) a.duration = target.toLong().coerceAtLeast(120)
                else if (d > 0) a.duration = (d * target / 500f).toLong().coerceAtLeast(40)
                if (a.startDelay > 0) a.startDelay = (a.startDelay * target / 500f).toLong()
            }
        }
    }
}

/**
 * Ressort amorti normalisé sur [0, 1] : démarre vite, puis s'installe sans à-coup.
 * [z] < 1 donne un tout petit dépassement (jamais visible à l'écran : la fenêtre est bornée).
 */
class HyperSpring(private val z: Double, private val w: Double) : android.view.animation.Interpolator {
    private fun raw(t: Double): Double =
        if (z >= 0.999) 1 - (1 + w * t) * exp(-w * t)
        else {
            val wd = w * sqrt(1 - z * z)
            1 - exp(-z * w * t) * (cos(wd * t) + z * w / wd * sin(wd * t))
        }
    private val end = raw(1.0)
    override fun getInterpolation(t: Float): Float {
        if (t <= 0f) return 0f
        if (t >= 1f) return 1f
        return (raw(t.toDouble()) / end).toFloat()
    }
}
