package com.mirai.dynamicdot.hook

import android.app.Activity
import android.content.Intent
import com.mirai.dynamicdot.dot.log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers

/**
 * Le launcher prévient le Dot quand l'écran d'accueil s'affiche.
 * Android 13 et 14 ne le signalent pas à SystemUI (aucun rappel de l'écouteur de tâches au retour à l'accueil) :
 * le Dot croyait l'app quittée toujours ouverte et gardait son activité (musique, minuteur…) cachée.
 */
object HomeSignal {
    fun install(cl: ClassLoader) {
        try {
            XposedHelpers.findAndHookMethod(Activity::class.java, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    val a = p.thisObject as? Activity ?: return
                    if (a.intent?.hasCategory(Intent.CATEGORY_HOME) != true) return
                    try {
                        a.sendBroadcast(Intent(com.mirai.dynamicdot.dot.DotController.ACTION_HOME).setPackage("com.android.systemui"))
                    } catch (_: Throwable) {}
                }
            })
            log("accueil signalé au Dot")
        } catch (t: Throwable) { log("accueil non signalé : $t") }
    }
}
