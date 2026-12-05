package com.mirai.dynamicdot.dot

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference

/**
 * Adapte la barre d'état d'Android à la taille du Dot : la zone des icônes de notification
 * se raccourcit pour ne jamais passer sous lui (le reste devient un point « … »), et toute
 * la barre s'efface quand le Dot se déplie, comme sur iOS.
 */
class StatusBarFit {
    private companion object { const val FADE_KEY = 0x7E4D4953 }
    private var root = WeakReference<View>(null)
    private var lastHide: Boolean? = null
    private var lastWidth = Int.MIN_VALUE

    private fun statusBar(): View? {
        root.get()?.let { if (it.isAttachedToWindow) return it }
        return try {
            val wmg = XposedHelpers.callStaticMethod(Class.forName("android.view.WindowManagerGlobal"), "getInstance")
            @Suppress("UNCHECKED_CAST")
            val roots = XposedHelpers.getObjectField(wmg, "mRoots") as List<Any>
            roots.firstNotNullOfOrNull { vri ->
                val v = XposedHelpers.callMethod(vri, "getView") as? View
                if ((v?.layoutParams as? WindowManager.LayoutParams)?.title == "StatusBar") v else null
            }?.also { v ->
                root = WeakReference(v)
                // La barre se remet en page sans arrêt (One UI surtout) : on réapplique le dernier ajustement à chaque fois
                v.viewTreeObserver.addOnGlobalLayoutListener { last?.let { (l, r, m, h) -> if (!busy) apply(l, r, m, h) } }
            }
        } catch (t: Throwable) { null }
    }

    private fun id(v: View, name: String) = v.resources.getIdentifier(name, "id", "com.android.systemui")

    private val natural = HashMap<Int, Int>()
    private val applied = HashMap<Int, Int>()

    /**
     * @param dotLeft / [dotRight] bords du Dot (px écran), @param hide vrai quand il est déplié.
     * À gauche : icônes de notification (et, sur One UI, les puces « en cours » à côté de l'heure) ;
     * à droite : icônes système. Chaque zone est raccourcie pour s'arrêter avant le Dot.
     */
    private data class Args(val l: Int, val r: Int, val m: Int, val h: Boolean)
    private var last: Args? = null
    private var busy = false

    fun apply(dotLeft: Int, dotRight: Int, margin: Int, hide: Boolean) {
        last = Args(dotLeft, dotRight, margin, hide)
        if (busy) return
        busy = true
        try { applyNow(dotLeft, dotRight, margin, hide) } finally { busy = false }
    }

    private fun applyNow(dotLeft: Int, dotRight: Int, margin: Int, hide: Boolean) {
        val bar = statusBar() ?: return
        val contents = bar.findViewById<View>(id(bar, "status_bar_contents"))
        if (contents != null && lastHide != hide) {
            lastHide = hide
            contents.animate().cancel()
            contents.animate().alpha(if (hide) 0f else 1f).setDuration(if (hide) 120 else 260).start()
        }
        val loc = IntArray(2)
        bar.findViewById<View>(id(bar, "notification_icon_area"))?.let { v ->
            v.getLocationOnScreen(loc)
            fit(v, dotLeft - loc[0] - margin)
        }
        // One UI mesure lui-même ces zones (« IndicatorGarden ») : on efface simplement ce qui passerait sous le Dot
        // (One UI réapplique sans cesse l'opacité et la taille de ses puces : on rogne donc la zone elle-même,
        // juste avant le premier élément qui passerait sous le Dot)
        bar.findViewById<ViewGroup>(id(bar, "samsung_notification_indicator_container"))?.let { g ->
            g.getLocationOnScreen(loc)
            val gx = loc[0]
            var cut = Int.MAX_VALUE
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c.visibility != View.VISIBLE || c.width == 0) continue
                c.getLocationOnScreen(loc)
                if (loc[0] + c.width > dotLeft - margin) cut = minOf(cut, loc[0] - gx)
            }
            val clip = if (cut == Int.MAX_VALUE) null else android.graphics.Rect(0, 0, cut.coerceAtLeast(0), g.height)
            if (clip != g.clipBounds) g.clipBounds = clip
        }
        bar.findViewById<View>(id(bar, "system_icon_area"))?.let { v ->
            v.getLocationOnScreen(loc)
            val rightEdge = loc[0] + v.width
            fit(v, rightEdge - dotRight - margin)
        }
    }

    private fun fade(v: View, under: Boolean) {
        val target = if (under) 0f else 1f
        if (v.getTag(FADE_KEY) == target) return
        v.setTag(FADE_KEY, target)
        v.animate().alpha(target).setDuration(160).start()
    }

    /** Borne la largeur de [v] à [avail] px (cachée s'il ne reste presque rien), sinon taille naturelle. */
    private fun fit(v: View, availRaw: Int) {
        val key = System.identityHashCode(v)
        val lp = v.layoutParams ?: return
        if (lp.width == ViewGroup.LayoutParams.WRAP_CONTENT && v.width > 0) natural[key] = v.width
        val nat = natural[key] ?: Int.MAX_VALUE
        val avail = availRaw.coerceAtLeast(0)
        val target = when {
            avail >= nat -> ViewGroup.LayoutParams.WRAP_CONTENT
            avail < 24 -> 0
            else -> avail
        }
        if (applied[key] == target) return
        applied[key] = target
        lp.width = target
        v.layoutParams = lp
        v.visibility = if (target == 0) View.INVISIBLE else View.VISIBLE
    }
}
