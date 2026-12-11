package com.mirai.dynamicdot.glass

import android.app.Dialog
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import com.mirai.dynamicdot.dot.log
import com.mirai.dynamicdot.glass.SystemGlass.Zone
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * Accroches dans SystemUI (AOSP / LineageOS 21). Chaque accroche est indépendante :
 * si une classe n'existe pas sur une ROM (One UI…), elle est simplement ignorée et le
 * journal le dit, ce qui sert à adapter le module.
 */
object SystemGlassHooks {

    private const val P = "com.android.systemui"

    @Volatile private var installed = false

    fun install(cl: ClassLoader) {
        if (installed) return
        installed = true
        hook("dessin des fonds") { backgrounds() }
        hook("cartes de notification") { notifications(cl) }
        hook("tuiles des réglages rapides") { quickSettings(cl) }
        hook("volume") { volume(cl) }
        hook("menu marche/arrêt") { powerMenu(cl) }
        hook("journal des fenêtres") { windowLog() }
        // One UI : son flou natif est repris tel quel (conteneur repéré par oneUiQs, marqué BLUR_TAG, géré dans drawBackground)
        if (!com.mirai.dynamicdot.dot.DotController.ONE_UI) hook("fonds des volets (transparents)") { clearScrims(cl) }
        else hook("icône visage One UI (remplacée par le Dot)") { oneUiFaceIcon(cl) }
    }

    /**
     * LineageOS : les volets notifications et réglages sont posés sur des voiles (« scrims ») noirs ou
     * blancs. On les remplace par un flou de ce qu'il y a derrière (capture réduite, floutée une fois
     * par image capturée) : le fond reste visible mais doux, et les cartes en verre restent lisibles.
     * Le voile des notifications devient transparent ; ceux de l'écran verrouillé et du code ne changent pas.
     */
    private fun clearScrims(cl: ClassLoader) {
        val cls = XposedHelpers.findClass("$P.scrim.ScrimView", cl)
        // Lue à chaque image : résolue une seule fois (absente : opacité 1, comme avant)
        val viewAlpha = try { XposedHelpers.findMethodBestMatch(cls, "getViewAlpha", *emptyArray<Class<*>>()) } catch (_: Throwable) { null }
        XposedBridge.hookAllMethods(cls, "onDraw", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!SystemGlass.settings.enabled) return
                val v = param.thisObject as View
                when (scrimName(v)) {
                    "scrim_notifications" -> param.result = null
                    "scrim_behind" -> {
                        val a = try { viewAlpha?.invoke(v) as? Float } catch (_: Throwable) { null } ?: 1f
                        // false : rendu logiciel avec une capture matérielle, le voile d'origine se dessine
                        if (ScrimBlur.draw(param.args[0] as Canvas, v, a)) param.result = null
                    }
                }
            }
        })
    }

    /** L'animation de visage du Dot remplace celle de One UI sur l'écran verrouillé. */
    private fun oneUiFaceIcon(cl: ClassLoader) {
        XposedHelpers.findAndHookMethod(android.widget.ImageView::class.java, "onDraw", Canvas::class.java, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if ((param.thisObject as View).getTag(HIDE_TAG) == true) param.result = null
            }
        })
    }

    private fun scrimName(v: View): String {
        (v.getTag(SCRIM_KEY) as? String)?.let { return it }
        val n = if (v.id != View.NO_ID) try { v.resources.getResourceEntryName(v.id) } catch (_: Throwable) { "" } else ""
        v.setTag(SCRIM_KEY, n)
        return n
    }
    private const val SCRIM_KEY = 0x7E4D4955

    private fun hook(name: String, block: () -> Unit) {
        try { block(); log("verre système : $name accroché") }
        catch (t: Throwable) { log("verre système : $name indisponible sur cette ROM ($t)") }
    }

    private fun dp(v: View, x: Float) = x * v.resources.displayMetrics.density

    // ---------------------------------------------------------------- fonds marqués

    /** Le verre se dessine juste avant le fond des vues marquées par SystemGlass.mark. */
    private fun backgrounds() {
        XposedHelpers.findAndHookMethod(View::class.java, "drawBackground", Canvas::class.java, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val v = param.thisObject as View
                if (v.getTag(BLUR_TAG) == true && SystemGlass.settings.enabled) {
                    // One UI dessine son propre flou (natif) : on le garde, et les cartes en verre réutilisent cette image
                    ScrimBlur.adoptNative(v)
                    return
                }
                if (v.getTag(SystemGlass.TAG_KEY) == null) return
                val sc = SystemGlass.beforeBackground(v, param.args[0] as Canvas)
                if (sc >= 0) param.setObjectExtra("sc", sc)
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                (param.getObjectExtra("sc") as? Int)?.let { (param.args[0] as Canvas).restoreToCount(it) }
            }
        })
    }

    // ---------------------------------------------------------------- notifications (volet, bannières, écran verrouillé)

    private fun notifications(cl: ClassLoader) {
        val radii8 = FloatArray(8)
        val radii4 = FloatArray(4)
        val rect = RectF()
        val cls = XposedHelpers.findClass("$P.statusbar.notification.row.NotificationBackgroundView", cl)
        // Champs lus à chaque image : résolus une seule fois (avant : recherche par nom à chaque lecture).
        // S'il en manque un sur cette ROM, l'accroche n'est pas posée : même rendu qu'avant (l'erreur partait
        // avant tout dessin), sans une trace d'erreur par carte et par image dans le journal.
        fun field(n: String) = XposedHelpers.findField(cls, n)
        val fExpanding = field("mExpandAnimationRunning")
        val fBackground = field("mBackground")
        val fWidth = field("mActualWidth")
        val fClipTop = field("mClipTopAmount")
        val fBottomClips = field("mBottomAmountClips")
        val fClipBottom = field("mClipBottomAmount")
        val fHeight = field("mActualHeight")
        val fRadii = field("mCornerRadii")
        XposedHelpers.findAndHookMethod(cls,
            "onDraw", Canvas::class.java, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!SystemGlass.enabled(Zone.NOTIFICATIONS)) return
                    val v = param.thisObject as View
                    val c = param.args[0] as Canvas
                    if (fExpanding.getBoolean(v)) return
                    if (fBackground.get(v) as? Drawable == null) return
                    val w = fWidth.getInt(v).takeIf { it > 0 } ?: v.width
                    val top = fClipTop.getInt(v)
                    val clipBottom = if (fBottomClips.getBoolean(v)) fClipBottom.getInt(v) else 0
                    val bottom = fHeight.getInt(v) - clipBottom
                    if (bottom - top < 4) return
                    (fRadii.get(v) as? FloatArray)?.copyInto(radii8)
                    radii4[0] = radii8[0]; radii4[1] = radii8[2]; radii4[2] = radii8[4]; radii4[3] = radii8[6]
                    rect.set(0f, top.toFloat(), w.toFloat(), bottom.toFloat())
                    if (SystemGlass.draw(c, v, v, rect, radii4)) {
                        param.setObjectExtra("sc", c.saveLayerAlpha(rect, SystemGlass.tintAlpha()))
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    (param.getObjectExtra("sc") as? Int)?.let { (param.args[0] as Canvas).restoreToCount(it) }
                }
            })
    }

    // ---------------------------------------------------------------- réglages rapides

    private fun quickSettings(cl: ClassLoader) {
        val tile = XposedHelpers.findClass("$P.qs.tileimpl.QSTileViewImpl", cl)
        var radiusId = -1 // identifiant de qs_corner_radius : la recherche par nom est lente, faite une fois (0 = absent)
        val wrap = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val v = param.thisObject as View
                // Déjà marquée : mark() ignorerait tout, inutile de recalculer le rayon (handleStateChanged est fréquent)
                if (v.getTag(SystemGlass.TAG_KEY) != null) return
                if (radiusId < 0) radiusId = v.resources.getIdentifier("qs_corner_radius", "dimen", P)
                val id = radiusId
                val r = if (id != 0) v.resources.getDimension(id) else dp(v, 28f)
                SystemGlass.mark(v, Zone.QUICK_SETTINGS, SystemGlass.radiusOf(v.background, r))
            }
        }
        XposedBridge.hookAllConstructors(tile, wrap)
        // la tuile peut recevoir un nouveau fond après sa création : on la rattrape à chaque état
        XposedBridge.hookAllMethods(tile, "handleStateChanged", wrap)
    }

    // ---------------------------------------------------------------- volume

    private fun volume(cl: ClassLoader) {
        val cls = XposedHelpers.findClass("$P.volume.VolumeDialogImpl", cl)
        val wrap = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val d = param.thisObject
                val radius = (XposedHelpers.getObjectField(d, "mDialogCornerRadius") as? Int)?.toFloat() ?: 0f
                for (f in listOf("mDialogRowsView", "mRingerAndDrawerContainer", "mSettingsView", "mODICaptionsView")) {
                    val v = try { XposedHelpers.getObjectField(d, f) as? View } catch (t: Throwable) { null } ?: continue
                    if (v.getTag(SystemGlass.TAG_KEY) != null) continue // déjà marquée : mark() ne ferait rien
                    SystemGlass.mark(v, Zone.VOLUME, if (radius > 0f) radius else SystemGlass.radiusOf(v.background, dp(v, 24f)))
                }
            }
        }
        XposedBridge.hookAllMethods(cls, "initDialog", wrap)
        // les vues peuvent être recréées à l'affichage : on les marque de nouveau
        XposedBridge.hookAllMethods(cls, "showH", wrap)
    }

    // ---------------------------------------------------------------- menu marche/arrêt

    private fun powerMenu(cl: ClassLoader) {
        val cls = XposedHelpers.findClass("$P.globalactions.GlobalActionsDialogLite\$ActionsDialogLite", cl)
        XposedHelpers.findAndHookMethod(cls, "onCreate", android.os.Bundle::class.java, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val root = (param.thisObject as Dialog).window?.decorView ?: return
                // les boutons sont ajoutés après coup : on habille à chaque mise en page
                // (hors de l'accroche : une exception ici ferait tomber SystemUI)
                root.viewTreeObserver.addOnGlobalLayoutListener(ViewTreeObserver.OnGlobalLayoutListener {
                    try { wrapTree(root, Zone.POWER_MENU, root) } catch (_: Throwable) {}
                })
            }
        })
    }

    /** Habille de verre les fonds « cartes et boutons » d'un arbre de vues. */
    fun wrapTree(v: View, zone: Zone, root: View) {
        val bg = v.background
        val small = dp(v, 32f)
        if (v !== root && bg != null && v.getTag(SystemGlass.TAG_KEY) == null &&
            v.width >= small && v.height >= small &&
            !(v.width >= root.width * 0.95f && v.height >= root.height * 0.6f) &&
            bg !is android.graphics.drawable.ColorDrawable
        ) {
            val round = if (kotlin.math.abs(v.width - v.height) < dp(v, 6f)) minOf(v.width, v.height) / 2f else dp(v, 24f)
            SystemGlass.mark(v, zone, SystemGlass.radiusOf(bg, round))
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) wrapTree(v.getChildAt(i), zone, root)
    }

    // ---------------------------------------------------------------- découverte (One UI…)

    /** Journalise chaque fenêtre de SystemUI : le titre suffit pour cibler une autre ROM. */
    private fun windowLog() {
        val wmg = Class.forName("android.view.WindowManagerGlobal")
        XposedBridge.hookAllMethods(wmg, "addView", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.args.getOrNull(0) as? View ?: return
                val lp = param.args.getOrNull(1) as? WindowManager.LayoutParams ?: return
                log("fenêtre SystemUI : « ${lp.title} » (${view.javaClass.name}, type ${lp.type})")
                // Rectangle de travail propre à cette fenêtre (certaines fenêtres de SystemUI ont leur propre fil)
                val tmp = android.graphics.Rect()
                // One UI : le volet réglages est fait de classes Samsung ; on repère ses blocs à chaque mise en page
                if (com.mirai.dynamicdot.dot.DotController.ONE_UI && lp.title?.toString() != "NotificationShade" && !lp.title.toString().startsWith("MirAi")) {
                    view.viewTreeObserver.addOnGlobalLayoutListener { try { oneUiQs(view, tmp) } catch (_: Throwable) {} }
                }
                // One UI ouvre cette fenêtre à chaque utilisation de la caméra avant (Face ID, selfie) pour dessiner
                // un anneau noir animé autour du trou : le Dot entoure déjà la caméra, on la rend invisible.
                if (com.mirai.dynamicdot.dot.DotController.ONE_UI && lp.title?.toString() == "ScreenDecorOverlay") {
                    view.clipBounds = NO_CLIP
                    view.viewTreeObserver.addOnPreDrawListener {
                        // hors de l'accroche : une exception ici ferait tomber SystemUI ; getClipBounds(tmp) n'alloue rien
                        try { if (!view.getClipBounds(tmp) || !tmp.isEmpty) view.clipBounds = NO_CLIP } catch (_: Throwable) {}
                        true
                    }
                }
                // Always On Display : il est dessiné dans la fenêtre du volet ; le cadenas du Dot y est ajouté
                if (lp.title?.toString() == "NotificationShade") com.mirai.dynamicdot.dot.DotController.shadeRoot = java.lang.ref.WeakReference(view)
                if (lp.title?.toString() == "NotificationShade" && com.mirai.dynamicdot.dot.DotController.ONE_UI) {
                    view.viewTreeObserver.addOnGlobalLayoutListener { try { oneUiQs(view, tmp) } catch (_: Throwable) {} }
                }
            }
        })
    }

    private val oneUiIds = setOf("tile_layout_background", "brightness_media_device_bar")

    /**
     * Blocs du volet réglages One UI : grille de tuiles, tuiles larges (Wi-Fi, Bluetooth), boutons ronds,
     * curseurs luminosité/volume. On ne change ni leur forme ni leurs couleurs : le verre se glisse dessous.
     */
    private const val BLUR_TAG = 0x7E4D4956
    private const val HIDE_TAG = 0x7E4D4957
    private const val CLIP_TAG = 0x7E4D4958
    private const val NAME_TAG = 0x7E4D4959

    /** Découpe vide (posée par copie : View.setClipBounds ne garde pas cet objet). */
    private val NO_CLIP = android.graphics.Rect()

    /** Nom court de chaque classe de vue, calculé une fois (getSimpleName alloue une chaîne à chaque appel). */
    private val simpleNames = java.util.concurrent.ConcurrentHashMap<Class<*>, String>()

    private class IdName(val id: Int, val name: String)

    /**
     * Nom de ressource de l'id de [v] (« » sans id), gardé sur la vue : oneUiQs repasse sur chaque vue à chaque
     * mise en page, et la recherche (appel natif) ne donne jamais autre chose pour le même id.
     */
    private fun entryName(v: View): String {
        val id = v.id
        if (id == View.NO_ID) return ""
        (v.getTag(NAME_TAG) as? IdName)?.let { if (it.id == id) return it.name }
        val n = try { v.resources.getResourceEntryName(id) } catch (_: Throwable) { "" }
        v.setTag(NAME_TAG, IdName(id, n))
        return n
    }

    private fun oneUiQs(v: View, tmp: android.graphics.Rect) {
        if (v.id != View.NO_ID && v.getTag(BLUR_TAG) == null) {
            val n = entryName(v)
            v.setTag(BLUR_TAG, n == "captured_blur_container")
            // icônes et animation « autour de la caméra » de One UI pendant la reconnaissance faciale : le Dot les remplace
            if (n == "bouncer_lock_icon" || n == "sec_lock_icon" || n == "keyguard_punch_hole_vi_animation_view") v.setTag(HIDE_TAG, true)
            // message « Aucun visage détecté » + bouton réessayer de One UI, juste sous le Dot : le Dot le remplace
            // (le bouton « réessayer » reste visible : on ne masque que l'icône et le message)
            if (n == "sec_lock_icon_view" || n == "bouncer_lock_icon_view" || n == "keyguard_biometric_error_text") v.setTag(CLIP_TAG, true)
        }
        // getClipBounds(tmp) : sans découpe (false) ou découpe non vide → on la vide (le getter allouait une copie)
        if (v.getTag(CLIP_TAG) == true && (!v.getClipBounds(tmp) || !tmp.isEmpty)) {
            v.clipBounds = NO_CLIP
        }
        if (v.getTag(SystemGlass.TAG_KEY) == null && v.background != null && v.width > 0) {
            val name = simpleNames.getOrPut(v.javaClass) { v.javaClass.simpleName }
            val idName = entryName(v)
            val radius = when {
                idName in oneUiIds -> SystemGlass.radiusOf(v.background, dp(v, 26f))
                name == "LargeTileView" -> v.height / 2f
                // les boutons ronds gardent leur rendu d'origine (leur couleur « activé » disparaissait sous le verre)
                name == "BrightnessVolumeRoundedView" -> v.height / 2f
                else -> -1f
            }
            // Les boutons ronds portent la couleur « activé » : on la garde presque opaque, le verre n'apparaît qu'au bord
            if (radius > 0f) SystemGlass.mark(v, Zone.QUICK_SETTINGS, radius, if (name == "QSIconViewImpl" || name == "LargeTileView") 235 else -1)
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) oneUiQs(v.getChildAt(i), tmp)
    }

    /** Arbre de vues de toutes les fenêtres de SystemUI, dans le journal (commande « dump_ui »). */
    fun dumpAll() {
        try {
            val wmg = XposedHelpers.callStaticMethod(Class.forName("android.view.WindowManagerGlobal"), "getInstance")
            @Suppress("UNCHECKED_CAST")
            val roots = XposedHelpers.getObjectField(wmg, "mRoots") as List<Any>
            for (vri in roots) {
                val root = XposedHelpers.callMethod(vri, "getView") as? View ?: continue
                val title = (root.layoutParams as? WindowManager.LayoutParams)?.title
                log("=== fenêtre « $title » visible=${root.isShown}")
                dump(root, 0)
            }
        } catch (t: Throwable) { log("dump impossible : $t") }
    }

    private fun dump(v: View, depth: Int) {
        if (depth > 18) return
        val id = try { if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else "" } catch (t: Throwable) { "" }
        if (v.isShown) log("${"  ".repeat(depth)}${v.javaClass.name} #$id ${v.width}x${v.height} bg=${v.background?.javaClass?.simpleName}")
        if (v is ViewGroup) for (i in 0 until v.childCount) dump(v.getChildAt(i), depth + 1)
    }
}
