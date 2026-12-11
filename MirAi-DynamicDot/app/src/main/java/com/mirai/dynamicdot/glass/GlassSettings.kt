package com.mirai.dynamicdot.glass

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Réglages du verre liquide. Écrits par l'app, lus par SystemUI via [SettingsProvider]
 * (SystemUI est un autre processus : il ne peut pas lire les préférences de l'app).
 */
data class GlassSettings(
    val enabled: Boolean = true,
    /** 0 = verre très teinté (lisible partout), 100 = verre presque incolore. */
    val transparency: Int = 55,
    /** Flou du fond, en dp. */
    val blur: Int = 10,
    /** Force de la déformation sur les bords, 0 à 100. */
    val refraction: Int = 50,
    /** Franges colorées sur les bords, 0 à 100. */
    val dispersion: Int = 35,
    /** Reflet lumineux sur le contour, 0 à 100. */
    val highlight: Int = 70,
    /** Le point au repos devient aussi en verre (sinon il reste noir et cache la caméra). */
    val glassWhenIdle: Boolean = false,
    /** Zones de l'interface système habillées de verre. */
    val notifications: Boolean = true,
    val quickSettings: Boolean = true,
    val volume: Boolean = true,
    val powerMenu: Boolean = true,
    /** Centre de notifications et centre de contrôle MirAi à la place du volet Android. */
    val panels: Boolean = true,
    /** Animations d'ouverture et de fermeture des apps façon HyperOS (dans le launcher). */
    val appAnim: Boolean = true,
    /** Vitesse en % (100 = référence ; plus grand = plus rapide). */
    val appAnimSpeed: Int = 100,
    /** Rebond de la fermeture, 0 à 100. */
    val appAnimBounce: Int = 70,
    /** AirPods : fenêtre à l'ouverture du boîtier, pause quand on retire un écouteur. */
    val podsPopup: Boolean = true,
    val podsEarPause: Boolean = true,
) {
    fun toMap(): Map<String, String> = mapOf(
        K_ENABLED to enabled.toString(),
        K_TRANSPARENCY to transparency.toString(),
        K_BLUR to blur.toString(),
        K_REFRACTION to refraction.toString(),
        K_DISPERSION to dispersion.toString(),
        K_HIGHLIGHT to highlight.toString(),
        K_IDLE to glassWhenIdle.toString(),
        K_NOTIF to notifications.toString(),
        K_QS to quickSettings.toString(),
        K_VOLUME to volume.toString(),
        K_POWER to powerMenu.toString(),
        K_PANELS to panels.toString(),
        K_APPANIM to appAnim.toString(),
        K_APPSPEED to appAnimSpeed.toString(),
        K_APPBOUNCE to appAnimBounce.toString(),
        K_PODS_POPUP to podsPopup.toString(),
        K_PODS_EAR to podsEarPause.toString(),
    )

    companion object {
        const val AUTHORITY = "com.mirai.dynamicdot.settings"
        val URI: Uri = Uri.parse("content://$AUTHORITY/glass")

        const val K_ENABLED = "enabled"
        const val K_TRANSPARENCY = "transparency"
        const val K_BLUR = "blur"
        const val K_REFRACTION = "refraction"
        const val K_DISPERSION = "dispersion"
        const val K_HIGHLIGHT = "highlight"
        const val K_IDLE = "idle"
        const val K_NOTIF = "notifications"
        const val K_QS = "quick_settings"
        const val K_VOLUME = "volume"
        const val K_POWER = "power_menu"
        const val K_PANELS = "mirai_panels"
        const val K_APPANIM = "app_anim"
        const val K_APPSPEED = "app_anim_speed"
        const val K_APPBOUNCE = "app_anim_bounce"
        const val K_PODS_POPUP = "pods_popup"
        const val K_PODS_EAR = "pods_ear_pause"

        private const val PREFS = "glass"

        fun fromMap(m: Map<String, String?>): GlassSettings {
            val d = GlassSettings()
            fun int(k: String, def: Int) = m[k]?.toIntOrNull() ?: def
            fun bool(k: String, def: Boolean) = m[k]?.toBooleanStrictOrNull() ?: def
            return GlassSettings(
                enabled = bool(K_ENABLED, d.enabled),
                transparency = int(K_TRANSPARENCY, d.transparency).coerceIn(0, 100),
                blur = int(K_BLUR, d.blur).coerceIn(0, 40),
                refraction = int(K_REFRACTION, d.refraction).coerceIn(0, 100),
                dispersion = int(K_DISPERSION, d.dispersion).coerceIn(0, 100),
                highlight = int(K_HIGHLIGHT, d.highlight).coerceIn(0, 100),
                glassWhenIdle = bool(K_IDLE, d.glassWhenIdle),
                notifications = bool(K_NOTIF, d.notifications),
                quickSettings = bool(K_QS, d.quickSettings),
                volume = bool(K_VOLUME, d.volume),
                powerMenu = bool(K_POWER, d.powerMenu),
                panels = bool(K_PANELS, d.panels),
                appAnim = bool(K_APPANIM, d.appAnim),
                appAnimSpeed = int(K_APPSPEED, d.appAnimSpeed).coerceIn(50, 200),
                appAnimBounce = int(K_APPBOUNCE, d.appAnimBounce).coerceIn(0, 100),
                podsPopup = bool(K_PODS_POPUP, d.podsPopup),
                podsEarPause = bool(K_PODS_EAR, d.podsEarPause),
            )
        }

        /** Côté app. */
        fun load(c: Context): GlassSettings =
            fromMap(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.mapValues { it.value?.toString() })

        /** Côté app : enregistre et prévient SystemUI. */
        fun save(c: Context, s: GlassSettings) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
                s.toMap().forEach { (k, v) -> putString(k, v) }
            }.commit()
            c.contentResolver.notifyChange(URI, null)
        }

        /** Côté SystemUI. Renvoie les valeurs par défaut si l'app ne répond pas. */
        fun query(c: Context): GlassSettings = queryOrNull(c) ?: GlassSettings()

        /** Comme [query], mais null si l'app ne répond pas (pour savoir s'il faut réessayer). */
        fun queryOrNull(c: Context): GlassSettings? = try {
            c.contentResolver.query(URI, null, null, null, null)?.use { cur ->
                val m = HashMap<String, String?>()
                while (cur.moveToNext()) m[cur.getString(0)] = cur.getString(1)
                fromMap(m)
            }
        } catch (t: Throwable) {
            null
        }
    }
}

/** Expose les réglages en lecture seule à SystemUI. */
class SettingsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
        val cur = MatrixCursor(arrayOf("key", "value"))
        GlassSettings.load(context!!).toMap().forEach { (k, v) -> cur.addRow(arrayOf(k, v)) }
        return cur
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
