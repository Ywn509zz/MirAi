package com.mirai.dynamicdot.hook

import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import com.mirai.dynamicdot.dot.log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * Paramètres One UI : l'entrée « MirAi » (activity-alias SettingsEntry, action EXTRA_SETTINGS) apparaît
 * sur la page d'accueil. Les Paramètres n'affichent ces entrées que pour les apps système :
 * dans le processus des Paramètres seulement, on présente MirAi comme telle.
 */
object SettingsHooks {
    private const val SELF = "com.mirai.dynamicdot"

    fun install(cl: ClassLoader) {
        try {
            val apm = XposedHelpers.findClass("android.app.ApplicationPackageManager", cl)
            var n = 0
            for (m in listOf("queryIntentActivitiesAsUser", "queryIntentActivities")) {
                n += XposedBridge.hookAllMethods(apm, m, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        @Suppress("UNCHECKED_CAST")
                        val list = p.result as? List<ResolveInfo> ?: return
                        for (ri in list) {
                            val ai = ri.activityInfo ?: continue
                            if (ai.packageName != SELF) continue
                            ai.applicationInfo.flags = ai.applicationInfo.flags or ApplicationInfo.FLAG_SYSTEM
                            try { XposedHelpers.setBooleanField(ri, "system", true) } catch (_: Throwable) {}
                        }
                    }
                }).size
            }
            log("Paramètres : entrée MirAi ${if (n > 0) "ajoutée" else "non accrochée"}")
        } catch (t: Throwable) { log("Paramètres : entrée MirAi impossible : $t") }
    }
}
