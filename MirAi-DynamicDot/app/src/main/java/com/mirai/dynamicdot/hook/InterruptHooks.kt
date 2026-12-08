package com.mirai.dynamicdot.hook

import android.service.notification.StatusBarNotification
import com.mirai.dynamicdot.dot.DotPolicy
import com.mirai.dynamicdot.dot.dlog
import com.mirai.dynamicdot.dot.log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * Le Dot remplace certaines animations de One UI :
 *  - la bulle (« heads-up ») des messages, appels et réveils, montrés par le Dot (écran déverrouillé ; verrouillé, One UI garde ses écrans) ;
 *  - l'animation de charge de One UI (le Dot montre sa pilule, même verrouillé) ;
 *  - la pastille animée de la batterie en haut de l'écran quand on branche le chargeur.
 * Si une accroche manque (autre version de One UI), le système garde simplement son animation.
 */
object InterruptHooks {
    private const val P = "com.android.systemui.statusbar.notification.interruption."

    fun install(cl: ClassLoader) {
        val decision = try { XposedHelpers.findClass(P + "VisualInterruptionDecisionProvider\$Decision", cl) } catch (t: Throwable) { null }
        val noHun: Any? = decision?.let { d ->
            java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(d)) { _, m, _ ->
                when (m.name) { "getShouldInterrupt" -> false; "getLogReason" -> "MirAi : montré par le Dot"; "hashCode" -> 7; "toString" -> "MirAiNoHeadsUp"; "equals" -> false; else -> null }
            }
        }
        var hun = 0
        for (cls in listOf(P + "VisualInterruptionDecisionProviderImpl", P + "NotificationInterruptStateProviderWrapper")) {
            val c = try { XposedHelpers.findClass(cls, cl) } catch (_: Throwable) { continue }
            for (name in listOf("makeAndLogHeadsUpDecision", "makeUnloggedHeadsUpDecision")) {
                hun += XposedBridge.hookAllMethods(c, name, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (noHun == null) return
                        val sbn = sbnOf(p.args.firstOrNull()) ?: return
                        if (DotPolicy.replacesHeadsUp(sbn) && decision.isInstance(p.result)) p.result = noHun
                    }
                }).size
            }
        }
        // One UI (fenêtre contextuelle « brève ») décide ici, avant l'Edge lighting
        try {
            val impl = XposedHelpers.findClass(P + "NotificationInterruptStateProviderImpl", cl)
            hun += XposedBridge.hookAllMethods(impl, "checkHeadsUp", object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    val sbn = sbnOf(p.args.firstOrNull()) ?: return
                    if (DotPolicy.replacesHeadsUp(sbn) && p.result == true) p.result = false
                }
            }).size
        } catch (_: Throwable) {}
        log("bulles du système : ${if (hun > 0) "remplacées par le Dot ($hun accroches)" else "non accrochées"}")

        // Pastille animée de la batterie (en haut) quand on branche le chargeur : le Dot s'en charge
        try {
            val sched = XposedHelpers.findClass("com.android.systemui.statusbar.events.SystemStatusAnimationSchedulerImpl", cl)
            XposedBridge.hookAllMethods(sched, "onStatusEvent", object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    val e = p.args.firstOrNull() ?: return
                    if (e.javaClass.name.contains("BatteryEvent") && com.mirai.dynamicdot.dot.DotController.instance != null) p.result = null
                }
            })
            log("pastille de charge du système : coupée")
        } catch (t: Throwable) { log("pastille de charge non accrochée : $t") }
        // Animation de charge One UI (écran verrouillé, AOD, Now Bar) : la pilule du Dot la remplace
        try {
            val pui = XposedHelpers.findClass("com.android.systemui.power.SecPowerUI", cl)
            val n = XposedBridge.hookAllMethods(pui, "skipChargingUi", object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (com.mirai.dynamicdot.dot.DotController.instance != null && p.result == false) {
                        log("animation de charge One UI remplacée par le Dot")
                        p.result = true
                    }
                }
            }).size
            log("animation de charge One UI : ${if (n > 0) "remplacée par le Dot" else "non accrochée"}")
        } catch (t: Throwable) { log("animation de charge One UI non accrochée : $t") }
    }

    /**
     * Processus « :edgelighting » : la pilule et la lueur au bord de Samsung. Le Dot (processus principal)
     * note dans Settings.Global le paquet qu'il vient de montrer ; ici on saute l'effet pour ce paquet.
     */
    fun installEdgeLighting(cl: ClassLoader) {
        try {
            val els = XposedHelpers.findClass("com.android.systemui.edgelighting.EdgeLightingService", cl)
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val n = XposedBridge.hookAllMethods(els, "startEdgeLighting", object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (replaying.get() == true) return
                    val pkg = p.args.firstOrNull() as? String ?: return
                    val ctx = p.thisObject as? android.content.Context ?: return
                    // L'Edge lighting part avant que SystemUI ait décidé (quelques ms) : on attend un instant,
                    // puis on ne le joue que si le Dot n'a pas pris cette notification.
                    p.result = null
                    val args = p.args.clone(); val m = p.method; val self = p.thisObject
                    main.postDelayed({
                        if (shownByDot(ctx, pkg)) { log("Edge lighting coupé ($pkg) : montré par le Dot"); return@postDelayed }
                        dlog("Edge lighting joué ($pkg)")
                        try { replaying.set(true); XposedBridge.invokeOriginalMethod(m, self, args) }
                        catch (t: Throwable) { log("Edge lighting rejoué en erreur : $t") }
                        finally { replaying.set(false) }
                    }, 220)
                }
            }).size
            log("Edge lighting : ${if (n > 0) "coupé pour le Dot" else "non accroché"}")
        } catch (t: Throwable) { log("Edge lighting non accroché : $t") }
    }

    private val replaying = ThreadLocal<Boolean>()

    private fun shownByDot(ctx: android.content.Context, pkg: String): Boolean {
        val v = try { java.io.File(ctx.filesDir, DotPolicy.SHOWN_KEY).readText() } catch (_: Throwable) { return false }
        val who = v.substringBefore('|'); val at = v.substringAfter('|').toLongOrNull() ?: 0L
        return who == pkg && android.os.SystemClock.elapsedRealtime() - at < 1500
    }

    /** Notification d'une entrée SystemUI (One UI : seul le champ mSbn existe, l'accesseur a été retiré). */
    private fun sbnOf(entry: Any?): StatusBarNotification? {
        if (entry == null) return null
        return try { XposedHelpers.getObjectField(entry, "mSbn") as? StatusBarNotification }
        catch (_: Throwable) { try { XposedHelpers.callMethod(entry, "getSbn") as? StatusBarNotification } catch (_: Throwable) { null } }
    }
}
