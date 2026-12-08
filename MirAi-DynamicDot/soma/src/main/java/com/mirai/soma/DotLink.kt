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

    fun send(c: Context, conv: Conversation, text: String, done: Boolean) {
        val open = PendingIntent.getActivity(
            c, conv.id.hashCode(),
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("conversation", conv.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        c.sendBroadcast(Intent(ACTION).setPackage("com.android.systemui")
            .putExtra("what", "soma_reply").putExtra("text", text).putExtra("done", done).putExtra("open", open))
    }
}
