package com.mirai.dynamicdot.dot

import android.app.Notification
import android.service.notification.StatusBarNotification

/**
 * Ce que le Dot prend en charge à la place de l'interface système (bulles, écran déverrouillé).
 * Partagé par le Dot (affichage) et les accroches de SystemUI (bulle du système coupée).
 */
object DotPolicy {
    private val clockPkgs = setOf("com.sec.android.app.clockpackage", "com.google.android.deskclock", "com.android.deskclock")

    /** Message d'une app de discussion : un aperçu, et une réponse possible directement depuis la notification. */
    fun isMessage(n: Notification): Boolean {
        val canReply = n.actions.orEmpty().any { a -> a.remoteInputs.orEmpty().any { it.allowFreeFormInput } }
        val ex = n.extras
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT) ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        val skip = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_GROUP_SUMMARY
        return canReply && text.isNotBlank() && n.flags and skip == 0
    }

    fun isCall(n: Notification): Boolean =
        n.category == Notification.CATEGORY_CALL || n.extras.getString(Notification.EXTRA_TEMPLATE).orEmpty().endsWith("\$CallStyle")

    fun isIncomingCall(n: Notification): Boolean {
        if (!isCall(n)) return false
        val type = n.extras.getInt("android.callType", 0)
        return type == 1 || (type == 0 && !n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && n.fullScreenIntent != null)
    }

    /** Réveil ou minuteur qui sonne (l'app demande le plein écran). */
    fun isRinging(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        return n.fullScreenIntent != null && (n.category == Notification.CATEGORY_ALARM || sbn.packageName in clockPkgs)
    }

    /** Le Dot montre cette notification lui-même : pas de bulle du système. */
    fun replacesHeadsUp(sbn: StatusBarNotification): Boolean {
        val dot = DotController.instance ?: return false
        if (dot.isLocked) return false // écran verrouillé : One UI garde ses écrans (appel, réveil)
        val n = sbn.notification ?: return false
        val yes = isMessage(n) || isCall(n) || isRinging(sbn)
        if (yes) try {
            // Pour le processus de l'Edge lighting (Samsung), qui suit juste après : « le Dot vient de montrer ce paquet »
            // (même appli, même dossier : un petit fichier suffit, les réglages globaux refusent cette clé)
            java.io.File(dot.app.filesDir, SHOWN_KEY).writeText(sbn.packageName + "|" + android.os.SystemClock.elapsedRealtime())
        } catch (t: Throwable) { log("note pour l'Edge lighting non écrite : $t") }
        return yes
    }

    const val SHOWN_KEY = "mirai_dot_shown"
}
