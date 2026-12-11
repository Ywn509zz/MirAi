package com.mirai.dynamicdot.hook

import android.app.Application
import android.app.Instrumentation
import android.os.Handler
import android.os.Looper
import com.mirai.dynamicdot.dot.DotController
import com.mirai.dynamicdot.dot.log
import com.mirai.dynamicdot.dot.dlog
import com.mirai.dynamicdot.glass.Dbg
import com.mirai.dynamicdot.glass.SystemGlassHooks
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Point d'entrée LSPosed.
 *
 * On ne s'accroche à aucune classe interne de SystemUI (elles diffèrent entre
 * LineageOS et One UI) : on attend juste que l'application SystemUI ait fini
 * son onCreate, puis on ajoute notre propre fenêtre depuis son processus.
 */
class Entry : IXposedHookLoadPackage, IXposedHookZygoteInit {

    override fun initZygote(sp: IXposedHookZygoteInit.StartupParam) { modulePath = sp.modulePath }

    /** AirPods : correctif natif dans le processus Bluetooth (canal de contrôle d'Apple, passage iPhone/Android). */
    private fun loadBluetoothFix() {
        val abi = android.os.Build.SUPPORTED_ABIS.first()
        try {
            System.load("$modulePath!/lib/$abi/libmirai_bt.so")
            log("Bluetooth : correctif AirPods chargé")
        } catch (t: Throwable) { log("Bluetooth : correctif AirPods impossible : $t") }
    }

    override fun handleLoadPackage(lp: XC_LoadPackage.LoadPackageParam) {
        when (lp.packageName) {
            SELF -> XposedHelpers.findAndHookMethod(
                "com.mirai.dynamicdot.app.ModuleStatus", lp.classLoader, "isActive",
                XC_MethodReplacement.returnConstant(true)
            )

            SYSTEMUI -> when (lp.processName) {
                SYSTEMUI -> hookSystemUi(lp.classLoader)
                // L'Edge lighting de Samsung tourne dans son propre processus
                "$SYSTEMUI:edgelighting" -> InterruptHooks.installEdgeLighting(lp.classLoader)
            }

            "com.android.bluetooth" -> if (lp.processName == lp.packageName) loadBluetoothFix()

            // Paramètres One UI : entrée « MirAi » sur la page d'accueil
            "com.android.settings" -> if (lp.processName == lp.packageName) SettingsHooks.install(lp.classLoader)

            // Launcher (Trebuchet sur LineageOS, Pixel Launcher dans la VM) : animations des apps
            // One UI Home : seulement la fermeture vers le Dot
            "com.sec.android.app.launcher" -> if (lp.processName == lp.packageName) {
                try { CloseToDot.install(lp.classLoader, "com.honeyspace.transition.anim.RectFSpringAnim") } catch (_: Throwable) {}
                HomeSignal.install(lp.classLoader)
            }

            else -> if (lp.processName == lp.packageName && isLauncher(lp.classLoader)) {
                try { CloseToDot.install(lp.classLoader, "com.android.quickstep.util.RectFSpringAnim") } catch (_: Throwable) {}
                HomeSignal.install(lp.classLoader)
                // Diagnostic seulement (aucun effet) : posé si le journal de mise au point est actif au démarrage du launcher.
                // Avant : une capture de pile et une ligne de journal à chaque geste accueil/récents.
                if (Dbg.on(DBG_LOG)) try {
                    XposedHelpers.findAndHookMethod("android.view.InputMonitor", lp.classLoader, "pilferPointers",
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (Dbg.on(DBG_LOG)) log("pilfer (launcher) par ${Throwable().stackTrace.drop(2).take(6).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName }}")
                            }
                        })
                } catch (t: Throwable) { log("pilfer launcher non accroché : $t") }
                try { LauncherAnimHooks.install(lp.classLoader) }
                catch (t: Throwable) { log("animations d'apps indisponibles dans ${lp.packageName} : $t") }
            }
        }
    }

    /** Un launcher Quickstep (celui qui anime les apps) : on le reconnaît à sa classe de transitions. */
    private fun isLauncher(cl: ClassLoader) = try {
        Class.forName("com.android.launcher3.QuickstepTransitionManager", false, cl); true
    } catch (t: Throwable) { false }

    private fun hookSystemUi(cl: ClassLoader) {
        log("chargé dans SystemUI")
        // Verre liquide de l'interface système (volet, bannières, réglages rapides, volume, menu)
        SystemGlassHooks.install(cl)
        QsVolumeHooks.install(cl)
        // Bulles, plein écran et pastille de charge du système : remplacés par le Dot
        try { InterruptHooks.install(cl) } catch (t: Throwable) { log("accroches des alertes indisponibles : $t") }
        // Reconnaissance faciale : le Dot joue son animation seulement quand le système cherche un visage
        val face = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) { DotController.instance?.onFaceAuth() }
        }
        // Samsung passe par d'autres noms (semAuthenticate…) : on accroche toute méthode qui lance une authentification
        for (cls in listOf("android.hardware.face.FaceManager", "com.samsung.android.bio.face.SemBioFaceManager")) {
            try {
                val c = XposedHelpers.findClass(cls, cl)
                val starts = setOf("authenticate", "authenticateExt", "semAuthenticate", "semAuthenticateExt")
                val names = c.declaredMethods.map { it.name }.filter { it in starts }.toSet()
                for (n in names) de.robv.android.xposed.XposedBridge.hookAllMethods(c, n, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) { dlog("visage : $cls.$n appelé"); DotController.instance?.onFaceAuth() }
                })
                for (n in c.declaredMethods.map { it.name }.filter { it == "sendAuthenticatedSucceeded" }.toSet()) {
                    de.robv.android.xposed.XposedBridge.hookAllMethods(c, n, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) { log("visage : reconnu"); DotController.instance?.onFaceSuccess() }
                    })
                }
                for (n in c.declaredMethods.map { it.name }.filter { it == "sendAuthenticatedFailed" || it == "sendErrorResult" }.toSet()) {
                    de.robv.android.xposed.XposedBridge.hookAllMethods(c, n, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) { log("visage : $n"); DotController.instance?.onFaceFail() }
                    })
                }
                log("visage : $cls accroché ($names)")
            } catch (_: Throwable) {}
        }
        // Les moniteurs de gestes de SystemUI (« edge-swipe ») volent le geste dès qu'il descend du bord haut,
        // ce qui coupe le suivi du doigt de nos panneaux : on les neutralise pendant qu'on le suit.
        try {
            XposedHelpers.findAndHookMethod(
                "android.view.InputMonitor", cl, "pilferPointers",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        // message (capture de pile comprise) construit seulement si le journal de mise au point est actif
                        if (Dbg.on(DBG_LOG)) log("pilfer appelé touching=${com.mirai.dynamicdot.panels.PanelManager.touching} par ${Throwable().stackTrace.drop(2).take(4).joinToString(" < ")}")
                        if (com.mirai.dynamicdot.panels.PanelManager.touching) param.result = null
                    }
                }
            )
        } catch (t: Throwable) { log("pilfer non accroché : $t") }
        XposedHelpers.findAndHookMethod(
            Instrumentation::class.java, "callApplicationOnCreate", Application::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val app = param.args[0] as? Application ?: return
                    if (app.packageName != SYSTEMUI || started) return
                    started = true
                    hookFullscreen(app.classLoader)
                    // Laisse SystemUI finir de poser la barre d'état avant d'ajouter le Dot
                    Handler(Looper.getMainLooper()).postDelayed({
                        try {
                            DotController(app).start()
                        } catch (t: Throwable) {
                            log("échec du démarrage : ${t.stackTraceToString()}")
                        }
                    }, 1500)
                }
            }
        )
    }

    private fun hookFullscreen(loader: ClassLoader) {
        // Plein écran (jeux, vidéos) : l'app demande à cacher la barre d'état → le Dot au repos se cache
        try {
            val cq = XposedHelpers.findClass("com.android.systemui.statusbar.CommandQueue", loader)
            de.robv.android.xposed.XposedBridge.hookAllMethods(cq, "onSystemBarAttributesChanged", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if ((param.args.getOrNull(0) as? Int) != 0) return // écran principal seulement
                    val types = param.args.getOrNull(5) as? Int ?: return
                    DotController.instance?.onStatusBarRequested(types and android.view.WindowInsets.Type.statusBars() != 0)
                    // l'app au premier plan : son activité (musique, minuteur…) quitte le Dot tant qu'elle est ouverte
                    DotController.instance?.onForegroundApp(param.args.firstOrNull { it is String } as? String)
                }
            })
            log("plein écran suivi")
        } catch (t: Throwable) { log("plein écran non suivi : $t") }
    }

    companion object {
        const val SELF = "com.mirai.dynamicdot"
        const val SYSTEMUI = "com.android.systemui"
        /** Même interrupteur que dlog (setprop debug.mirai.log 1), lu par Dbg (cache d'une seconde). */
        private const val DBG_LOG = "debug.mirai.log"
        @Volatile private var started = false
        @Volatile var modulePath = ""
    }
}
