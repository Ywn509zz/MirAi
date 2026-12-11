package com.mirai.dynamicdot.hook

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import com.mirai.dynamicdot.dot.Glyph
import com.mirai.dynamicdot.dot.PodsBridge
import com.mirai.dynamicdot.dot.log
import com.mirai.dynamicdot.panels.PodsSheet
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference

/**
 * Barre de volume du centre de contrôle One UI, comme sur iPhone : quand les AirPods sont connectés,
 * son icône devient celle des AirPods, et l'appui long ouvre leurs réglages (contrôle du bruit, audio spatial).
 * Sans AirPods, rien ne change (l'appui long de Samsung ouvre son détail du son).
 */
object QsVolumeHooks {
    private const val TAG = "mirai_pods_icon"
    private val icons = ArrayList<WeakReference<FrameLayout>>()
    private var listening = false

    fun install(cl: ClassLoader) {
        // 1) L'appui long : le Runnable que Samsung poste après ~0,5 s de doigt immobile
        try {
            val run = XposedHelpers.findClass("com.android.systemui.qs.bar.VolumeSeekBar\$initialize\$1\$1\$1", cl)
            XposedHelpers.findAndHookMethod(run, "run", object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (!PodsBridge.up) return
                    val v = XposedHelpers.getObjectField(p.thisObject, "\$v") as? View ?: return
                    val owner = XposedHelpers.getObjectField(p.thisObject, "this\$0")
                    try { XposedHelpers.setBooleanField(owner, "isLongPressed", true) } catch (_: Throwable) {}
                    v.isPressed = false
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    PodsSheet.show(v, null)
                    p.result = null
                }
            })
            log("centre de contrôle One UI : appui long du volume accroché (AirPods)")
        } catch (t: Throwable) { log("centre de contrôle One UI : appui long du volume non accroché ($t)") }

        // 2) L'icône : AirPods à la place du logo Bluetooth
        try {
            val icon = XposedHelpers.findClass("com.android.systemui.volume.view.icon.QPVolumeIcon", cl)
            XposedBridge.hookAllMethods(icon, "updateLayout", object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    val f = p.thisObject as? FrameLayout ?: return
                    if (icons.none { it.get() === f }) { icons.removeAll { it.get() == null }; icons += WeakReference(f) }
                    // l'écouteur tourne hors de l'accroche (appelé par le Dot) : une exception y ferait tomber SystemUI
                    if (!listening) { listening = true; PodsBridge.listeners += { try { icons.forEach { r -> r.get()?.let(::apply) } } catch (_: Throwable) {} } }
                    apply(f)
                }
            })
        } catch (t: Throwable) { log("centre de contrôle One UI : icône du volume non accrochée ($t)") }
    }

    private fun apply(f: FrameLayout) {
        var over = f.findViewWithTag<ImageView>(TAG)
        val pods = PodsBridge.up
        if (pods && over == null) {
            over = ImageView(f.context).apply { tag = TAG; setImageDrawable(Glyph(Glyph.Kind.HEADPHONES, 0xFFFFFFFF.toInt())) }
            f.addView(over, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        for (i in 0 until f.childCount) {
            val c = f.getChildAt(i)
            if (c === over) c.visibility = if (pods) View.VISIBLE else View.GONE
            else c.alpha = if (pods) 0f else 1f
        }
    }
}
