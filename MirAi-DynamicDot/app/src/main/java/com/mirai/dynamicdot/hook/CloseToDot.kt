package com.mirai.dynamicdot.hook

import android.app.ActivityManager
import android.graphics.RectF
import android.provider.Settings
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
    @Volatile private var retargetedAt = 0L

    fun install(cl: ClassLoader, springAnimClass: String) {
        val cls = XposedHelpers.findClass(springAnimClass, cl)
        XposedBridge.hookAllConstructors(cls, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val config = p.args.firstOrNull { it != null && it.javaClass.name.contains("SpringConfig") } ?: return
                val dot = target() ?: return
                try {
                    XposedHelpers.setObjectField(config, "targetRect", dot)
                    log("launcher : fermeture dirigée vers le Dot $dot")
                } catch (t: Throwable) { log("launcher : cible du Dot impossible ($t)") }
            }
        })
        log("launcher : fermeture vers le Dot accrochée ($springAnimClass)")
    }

    const val ACTION_CLOSING = "com.mirai.dynamicdot.action.APP_CLOSING"

    /**
     * One UI Home : dès que la fermeture d'une app commence, on prévient SystemUI (le Dot), qui joue
     * l'animation « l'app rentre dans le Dot » par-dessus celle du launcher. Android ne prévient SystemUI
     * qu'à la fin, trop tard ; le launcher, lui, sait tout de suite.
     */
    fun installOneUiSignal(cl: ClassLoader) {
        val cls = XposedHelpers.findClass("com.honeyspace.transition.anim.floating.FloatingInputData", cl)
        var lastSent = 0L
        XposedBridge.hookAllConstructors(cls, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                try {
                    val start = XposedHelpers.getObjectField(p.thisObject, "startRect") as? RectF ?: return
                    val end = XposedHelpers.getObjectField(p.thisObject, "endRect") as? RectF ?: return
                    if (start.width() * start.height() <= end.width() * end.height() * 2f) return // ouverture
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastSent < 800) return
                    val pkg = closingPkg() ?: return
                    lastSent = now
                    val ctx = currentApp() ?: return
                    ctx.sendBroadcast(android.content.Intent(ACTION_CLOSING).setPackage("com.android.systemui").putExtra("pkg", pkg))
                } catch (t: Throwable) { log("One UI Home : signal de fermeture impossible ($t)") }
            }
        })
        log("One UI Home : signal de fermeture vers le Dot accroché")
    }

    private fun currentApp() = XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityThread"), "currentApplication") as? android.content.Context

    /** App qui se ferme, si elle a une activité dans le Dot. */
    private fun closingPkg(): String? {
        val ctx = currentApp() ?: return null
        val v = Settings.Global.getString(ctx.contentResolver, KEY) ?: return null
        val pkgs = v.substringBefore(';').split(',').filter { it.isNotEmpty() }.toSet()
        if (pkgs.isEmpty()) return null
        val top = try {
            @Suppress("DEPRECATION")
            (ctx.getSystemService(ActivityManager::class.java).getRunningTasks(1).firstOrNull() as? android.app.TaskInfo)?.topActivity?.packageName
        } catch (t: Throwable) { null } ?: return null
        return top.takeIf { it in pkgs }
    }

    /**
     * One UI Home : la fermeture « vole » la fenêtre de startRect (l'écran) à endRect (l'icône) via
     * FloatingInputData. On remplace endRect par la forme du Dot quand l'app a une activité en cours.
     */
    fun installOneUi(cl: ClassLoader) {
        // One UI calcule la destination finale de la fenêtre (finalEndRect) depuis l'icône — et la recalcule
        // à chaque image tant que l'icône bouge. On la remplace par le Dot à chaque calcul.
        val player = XposedHelpers.findClass("com.honeyspace.transition.anim.floating.FloatingAnimator\$Player", cl)
        val hook = object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                // fermeture seulement : One UI vise une petite icône (à l'ouverture, la destination est la fenêtre entière)
                val cur = try { XposedHelpers.getObjectField(p.thisObject, "finalEndRect") as? android.graphics.Rect } catch (_: Throwable) { null } ?: return
                val ctx = (XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityThread"), "currentApplication") as? android.content.Context) ?: return
                val dm = ctx.resources.displayMetrics
                if (cur.width().toLong() * cur.height() > dm.widthPixels.toLong() * dm.heightPixels / 4) return
                val dot = target() ?: return
                try {
                    val r = android.graphics.Rect(dot.left.toInt(), dot.top.toInt(), dot.right.toInt(), dot.bottom.toInt())
                    // même passage « accueil → fenêtre » que One UI applique à sa propre destination
                    try {
                        val m = (XposedHelpers.callMethod(p.thisObject, "getHomeToWindowMatrix") as? kotlin.Pair<*, *>)?.first as? android.graphics.Matrix
                        if (m != null && !m.isIdentity) {
                            val f = RectF(r); m.mapRect(f); r.set(f.left.toInt(), f.top.toInt(), f.right.toInt(), f.bottom.toInt())
                        }
                    } catch (_: Throwable) {}
                    XposedHelpers.setObjectField(p.thisObject, "finalEndRect", r)
                    if (android.os.SystemClock.uptimeMillis() - retargetedAt > 1000) log("One UI Home : fermeture dirigée vers le Dot $r (${p.method.name})")
                    retargetedAt = android.os.SystemClock.uptimeMillis()
                } catch (t: Throwable) { log("One UI Home : cible du Dot impossible ($t)") }
            }
        }
        XposedBridge.hookAllMethods(player, "setupFinalRect", hook)
        XposedBridge.hookAllMethods(player, "setupNoTargetFinalRect", hook)
        log("One UI Home : fermeture vers le Dot accrochée")
    }


    /** Forme du Dot si l'app qui se ferme a une activité en cours, sinon null. */
    private fun target(): RectF? {
        val ctx = (XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityThread"), "currentApplication") as? android.content.Context) ?: return null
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
