package com.mirai.soma

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Réponse de Sōma affichée dans le Dynamic Dot (module MirAi dans l'interface système).
 * Tirer le Dot vers le bas ouvre l'app sur la conversation.
 */
object DotLink {
    private const val ACTION = "com.mirai.dynamicdot.action.CONTROL"
    private const val SYSTEMUI = "com.android.systemui"

    // Le même PendingIntent sert pour toute une conversation (envoyé jusqu'à ~8 fois/s pendant l'écriture) :
    // on le garde au lieu de le redemander à chaque fois au système. Utilisé sur le fil principal seulement.
    private var openFor: String? = null
    private var open: PendingIntent? = null

    /** Message vers le module MirAi dans SystemUI (réponse de Sōma, mode des AirPods…). */
    fun broadcast(c: Context, fill: Intent.() -> Unit) {
        c.sendBroadcast(Intent(ACTION).setPackage(SYSTEMUI).apply(fill))
    }

    fun send(c: Context, conv: Conversation, text: String, done: Boolean) {
        val pi = open?.takeIf { openFor == conv.id } ?: PendingIntent.getActivity(
            c, conv.id.hashCode(),
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("conversation", conv.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ).also { open = it; openFor = conv.id }
        broadcast(c) { putExtra("what", "soma_reply").putExtra("text", text).putExtra("done", done).putExtra("open", pi) }
    }
}
