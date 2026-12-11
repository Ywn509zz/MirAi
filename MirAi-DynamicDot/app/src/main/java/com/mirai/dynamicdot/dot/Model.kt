package com.mirai.dynamicdot.dot

import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log

data class MediaInfo(
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val playing: Boolean,
    /** Position (ms) mesurée à [posTime] (elapsedRealtime), durée totale (ms), vitesse. */
    val position: Long = 0,
    val duration: Long = 0,
    val posTime: Long = 0,
    val speed: Float = 1f,
)

data class CallInfo(
    val key: String,
    val name: String,
    val incoming: Boolean,
    val whenMs: Long,
    val showTimer: Boolean,
    val answer: PendingIntent?,
    val decline: PendingIntent?,
    val hangUp: PendingIntent?,
    val content: PendingIntent?,
)

data class TimerInfo(
    val key: String,
    val label: String,
    val whenMs: Long,
    val countDown: Boolean,
    val content: PendingIntent?,
    val actions: List<Pair<String, PendingIntent>>,
)

data class AlertInfo(
    val key: String,
    val icon: Drawable?,
    val iconIsAppIcon: Boolean,
    val title: String,
    val text: String,
    val content: PendingIntent?,
    val app: String = "",
    /** Réponse directe (action « Répondre » de l'app) : null si l'app ne la propose pas. */
    val reply: PendingIntent? = null,
    val inputs: Array<android.app.RemoteInput>? = null,
)

data class AlarmInfo(
    val key: String,
    val title: String,
    val text: String,
    val content: PendingIntent?,
    val actions: List<Pair<String, PendingIntent>>,
)

/** Événement de batterie montré par le Dot. */
data class ChargeInfo(val kind: Kind, val level: Int) {
    enum class Kind { PLUGGED, UNPLUGGED, LOW }
}

/** Événement passager montré dans la pilule : écouteurs connectés, mode de sonnerie. */
data class FlashInfo(val kind: Kind, val label: String, val level: Int = -1) {
    enum class Kind { HEADPHONES, RING, VIBRATE, SILENT, LISTEN, PODS_LOW }
}

/** Navigation en cours (Google Maps, Waze) : prochaine direction. */
data class NavInfo(
    val key: String,
    val distance: String,
    val instruction: String,
    val arrow: Bitmap?,
    val content: PendingIntent?,
)

/** Balise des AirPods (boîtier ouvert) : batteries en %, -1 si inconnue. */
data class CaseInfo(
    val left: Int, val right: Int, val case: Int,
    val leftCharging: Boolean, val rightCharging: Boolean, val caseCharging: Boolean,
    val connected: Boolean,
)

/** Enregistrement de l'écran en cours. */
data class RecInfo(val key: String, val whenMs: Long, val content: PendingIntent?, val stop: PendingIntent?)

enum class Mode(val expanded: Boolean) {
    IDLE(false),
    AUTH(false),
    COMPACT_MEDIA(false), COMPACT_TIMER(false), COMPACT_CALL(false), COMPACT_NAV(false), COMPACT_REC(false),
    EXP_MEDIA(true), EXP_TIMER(true), EXP_CALL(true), EXP_CALL_IN(true), EXP_NAV(true), EXP_REC(true),
    /** Écouteurs connectés, passage en silencieux ou vibreur : pilule élargie un instant. */
    FLASH(false),
    /** Réponse de Sōma (bouton latéral) : elle s'écrit dans le Dot ; tirer vers le bas ouvre l'app. */
    SOMA(true),
    /** AirPods : batterie de chaque écouteur et du boîtier, modes d'écoute. */
    EXP_PODS(true),
    /** Boîtier des AirPods ouvert près du téléphone : fenêtre façon iPhone (batteries, Connecter). */
    CASE(true),
    ALERT(true),
    /** Chargeur branché ou retiré, batterie faible : pilule élargie quelques secondes. */
    CHARGE(false),
    /** Lampe torche allumée ou éteinte : pilule élargie un instant, faisceau animé. */
    TORCH(false),
    /** Réveil ou minuteur qui sonne (téléphone déverrouillé ; verrouillé, One UI garde son écran). */
    ALARM(true);

    val compact get() = this == COMPACT_MEDIA || this == COMPACT_TIMER || this == COMPACT_CALL || this == COMPACT_NAV || this == COMPACT_REC
}

/** Couleurs MirAi (mêmes que la page de présentation). */
object Palette {
    const val PILL = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val MUTED = 0xFFA9B1D6.toInt()
    const val LILAC = 0xFFD88CFF.toInt()
    const val ELECTRIC = 0xFF4C5BFF.toInt()
    const val ORANGE = 0xFFFFB224.toInt()
    const val GREEN = 0xFF30D158.toInt()
    const val RED = 0xFFFF453A.toInt()
    const val CHIP = 0xFF26262E.toInt()
}

/**
 * Journal de mise au point : silencieux par défaut, activé avec `setprop debug.mirai.log 1`
 * (mesures image par image, gestes, égaliseur… trop bavards pour tourner en permanence).
 */
fun dlog(msg: String) {
    if (dlogOn()) log(msg)
}

/** SystemProperties.getBoolean, cherchée une seule fois (null hors de LSPosed ou si elle manque). */
private val sysPropBoolean: java.lang.reflect.Method? by lazy {
    try {
        de.robv.android.xposed.XposedHelpers.findMethodExact(
            Class.forName("android.os.SystemProperties"), "getBoolean", String::class.java, Boolean::class.javaPrimitiveType
        )
    } catch (_: Throwable) { null }
}

/**
 * Journal de mise au point actif ? Lu à chaque appel (setprop pris en compte tout de suite), sans recherche
 * réflexive. Dans les chemins fréquents, `if (dlogOn()) dlog("…")` évite même de construire le message.
 */
fun dlogOn(): Boolean = try {
    sysPropBoolean?.invoke(null, "debug.mirai.log", false) as? Boolean ?: false
} catch (_: Throwable) { false }

fun log(msg: String) {
    Log.i("MiraiDot", msg)
    try {
        de.robv.android.xposed.XposedBridge.log("[MiraiDot] $msg")
    } catch (_: Throwable) {
        // hors de LSPosed (app elle-même)
    }
}

fun Drawable.toBitmapOrNull(size: Int = 160): Bitmap? = try {
    if (this is BitmapDrawable && bitmap != null) bitmap
    else Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
        val c = Canvas(it)
        setBounds(0, 0, size, size)
        draw(c)
    }
} catch (t: Throwable) {
    null
}

/** Respecte le réglage « échelle d'animation » d'Android (0 = animations coupées : délais normaux). */
fun animScale(): Float = android.animation.ValueAnimator.getDurationScale().let { if (it <= 0f) 1f else it }
fun scaled(ms: Long): Long = (ms * animScale()).toLong()
