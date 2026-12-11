package com.mirai.dynamicdot.hook

import android.app.ActivityManager
import android.graphics.RectF
import android.provider.Settings
import com.mirai.dynamicdot.dot.dlog
import com.mirai.dynamicdot.dot.log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * Fermeture d'une app qui a une activité en cours dans le Dot : le launcher la fait rentrer dans le Dot
 * au lieu de son icône, comme sur iOS. SystemUI publie dans [KEY] les apps concernées et la forme du Dot ;
 * ici, dans le launcher (One UI Home ou Trebuchet), on change la cible du ressort de fermeture.
 */
object CloseToDot {
    const val KEY = "mirai_dot_target"

    fun install(cl: ClassLoader, springAnimClass: String) {
        val cls = XposedHelpers.findClass(springAnimClass, cl)
        XposedBridge.hookAllConstructors(cls, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val config = p.args.firstOrNull { it != null && it.javaClass.name.contains("SpringConfig") } ?: return
                val dot = target() ?: return
                try {
                    XposedHelpers.setObjectField(config, "targetRect", dot)
                    dlog("launcher : fermeture dirigée vers le Dot $dot")
                } catch (t: Throwable) { log("launcher : cible du Dot impossible ($t)") }
            }
        })
        log("launcher : fermeture vers le Dot accrochée ($springAnimClass)")
    }

    /** ActivityThread.currentApplication, résolue une fois (même recherche que XposedHelpers.callStaticMethod). */
    private val currentApplication by lazy {
        XposedHelpers.findMethodBestMatch(Class.forName("android.app.ActivityThread"), "currentApplication", *emptyArray<Class<*>>())
    }

    /** Forme du Dot si l'app qui se ferme a une activité en cours, sinon null. */
    private fun target(): RectF? {
        val ctx = (currentApplication.invoke(null) as? android.content.Context) ?: return null
        val v = Settings.Global.getString(ctx.contentResolver, KEY) ?: return null
        val parts = v.split(';')
        if (parts.size < 2) return null
        val pkgs = parts[0].split(',').filter { it.isNotEmpty() }.toSet()
        if (pkgs.isEmpty()) return null
        // l'app qui se ferme : celle que SystemUI voit encore au premier plan (le launcher voit déjà l'accueil)
        val top = parts.getOrNull(2)?.takeIf { it.isNotEmpty() } ?: try {
            @Suppress("DEPRECATION")
            (ctx.getSystemService(ActivityManager::class.java).getRunningTasks(1).firstOrNull() as? android.app.TaskInfo)?.topActivity?.packageName
        } catch (t: Throwable) { null } ?: return null
        // Android a peut-être déjà annoncé l'accueil : on prend alors l'app quittée il y a moins de 2 s
        val left = parts.getOrNull(3)?.split(',')
        val recentLeft = left?.getOrNull(0)?.takeIf { (left.getOrNull(1)?.toLongOrNull() ?: 0L) > System.currentTimeMillis() - 2000 }
        if (top !in pkgs && recentLeft !in pkgs) return null
        val n = parts[1].split(',').mapNotNull { it.toFloatOrNull() }
        if (n.size < 4) return null
        // Le launcher garde les proportions de l'icône (carrée) : visée sur toute la largeur du Dot, elle finissait
        // plus haute que la pilule et une bande colorée dépassait dessous. On vise un carré au centre du Dot,
        // entièrement caché par la pilule noire : l'app rentre dans le Dot, puis le Dot s'ouvre sur l'activité.
        val dot = RectF(n[0], n[1], n[2], n[3])
        val side = dot.height() * 0.8f
        return RectF(dot.centerX() - side / 2, dot.centerY() - side / 2, dot.centerX() + side / 2, dot.centerY() + side / 2)
    }
}
