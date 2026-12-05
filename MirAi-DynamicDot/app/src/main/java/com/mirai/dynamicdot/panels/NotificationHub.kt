package com.mirai.dynamicdot.panels

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Liste des notifications en cours, alimentée par l'écouteur « système » du Dot.
 * Le centre de notifications MirAi l'affiche et s'en sert pour effacer.
 */
object NotificationHub {
    private val items = LinkedHashMap<String, StatusBarNotification>()
    private val observers = ArrayList<() -> Unit>()
    var listener: NotificationListenerService? = null

    fun reset(list: Collection<StatusBarNotification>) {
        items.clear(); list.forEach { items[it.key] = it }; notifyObservers()
    }
    fun post(sbn: StatusBarNotification) { items[sbn.key] = sbn; notifyObservers() }
    fun remove(key: String) { if (items.remove(key) != null) notifyObservers() }

    fun observe(fn: () -> Unit) { observers += fn }
    fun unobserve(fn: () -> Unit) { observers -= fn }
    private fun notifyObservers() = observers.toList().forEach { it() }

    /** Notifications à montrer, les plus récentes d'abord (sans les résumés de groupe ni la musique). */
    fun visible(): List<StatusBarNotification> {
        val all = items.values.filter { it.packageName != "android" || it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) != null }
        val groupsWithChildren = all.filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
            .mapNotNull { it.groupKey }.toSet()
        return all.filter { sbn ->
            val n = sbn.notification
            val summary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0
            val media = n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)
            // Résumés de groupe (dont ceux qu'Android crée tout seul) : sans titre ni texte, rien à montrer
            val empty = n.extras.getCharSequence(Notification.EXTRA_TITLE).isNullOrBlank() &&
                n.extras.getCharSequence(Notification.EXTRA_TEXT).isNullOrBlank()
            !(summary && (sbn.groupKey in groupsWithChildren || empty)) && !media && !empty
        }.sortedByDescending { it.postTime }
    }

    fun clearable(sbn: StatusBarNotification) = sbn.isClearable

    fun cancel(key: String) { try { listener?.cancelNotification(key) } catch (_: Throwable) {} }
    fun cancelAll() { try { listener?.cancelAllNotifications() } catch (_: Throwable) {} }
}
