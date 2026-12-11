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
        var hun = 0
        // Sans la classe Decision, ces accroches ne pouvaient rien changer (elles sortaient aussitôt) : on ne les pose pas
        if (decision != null) for (cls in listOf(P + "VisualInterruptionDecisionProviderImpl", P + "NotificationInterruptStateProviderWrapper")) {
            val c = try { XposedHelpers.findClass(cls, cl) } catch (_: Throwable) { continue }
            for (name in listOf("makeAndLogHeadsUpDecision", "makeUnloggedHeadsUpDecision")) {
                hun += XposedBridge.hookAllMethods(c, name, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        val sbn = sbnOf(p.args.firstOrNull()) ?: return
                        val r = p.result ?: return
                        if (DotPolicy.replacesHeadsUp(sbn) && decision.isInstance(r)) noHeadsUp(r)?.let { p.result = it }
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

    private const val REASON = "MirAi : montré par le Dot"
    private val noHunMakers = HashMap<Class<*>, (Any) -> Any?>()

    /**
     * La même décision d'Android, mais « pas de bulle ». On ne modifie JAMAIS l'objet reçu : sur Android 14
     * (voie « Wrapper ») c'est une constante d'enum partagée, et ailleurs un singleton ; le changer couperait
     * toutes les bulles du système. Selon la version :
     *  - enum (Android 14, Wrapper) : la constante dont le drapeau vaut false ;
     *  - classe (Android 16, DecisionImpl(String, Boolean)) : une instance neuve, qu'Android relit comme DecisionImpl
     *    (un objet de remplacement le faisait planter à chaque notification) ;
     *  - classe inconnue : null, la bulle du système reste.
     */
    private fun noHeadsUp(orig: Any): Any? {
        val maker = synchronized(noHunMakers) {
            noHunMakers.getOrPut(orig.javaClass) {
                val c = orig.javaClass
                val bool = Boolean::class.javaPrimitiveType
                val field = c.declaredFields.firstOrNull { it.type == bool && it.name.contains("shouldInterrupt", ignoreCase = true) }
                    ?.apply { isAccessible = true }
                val enumNo = if (c.isEnum) c.enumConstants?.firstOrNull { k ->
                    if (field != null) !field.getBoolean(k) else (k as Enum<*>).name.contains("NOT", ignoreCase = true)
                } else null
                val ctor = if (c.isEnum) null else c.declaredConstructors.firstOrNull { k ->
                    val ps = k.parameterTypes
                    ps.size == 2 && ps.contains(bool) && ps.contains(String::class.java)
                }?.apply { isAccessible = true }
                when {
                    enumNo != null -> { _: Any -> enumNo }
                    ctor != null -> { _: Any -> ctor.newInstance(*ctor.parameterTypes.map { if (it == bool) false else REASON }.toTypedArray()) }
                    else -> { _: Any -> null }
                }.also { log("bulles du système : décision ${c.simpleName} ${if (enumNo != null) "→ $enumNo" else if (ctor != null) "recréée" else "inconnue, bulle laissée"}") }
            }
        }
        return try { maker(orig) } catch (t: Throwable) { dlog("bulle : décision non modifiée ($t)"); null }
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
