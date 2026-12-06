package com.mirai.soma

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.text.Normalizer
import java.util.Date
import java.util.Locale
import java.util.UUID

data class Message(val fromUser: Boolean, val text: String)

class Conversation(val id: String, var title: String, var updated: Long, val messages: MutableList<Message>) {
    fun dateLabel(): String = SimpleDateFormat("d MMM", Locale.FRENCH).format(Date(updated))
}

/** Conversations gardées sur le téléphone uniquement (rien ne part ailleurs). */
class Store(c: Context) {
    private val prefs = c.getSharedPreferences("soma", Context.MODE_PRIVATE)

    var ecoMode: Boolean
        get() = prefs.getBoolean("eco", false)
        set(v) = prefs.edit().putBoolean("eco", v).apply()

    fun all(): MutableList<Conversation> {
        val arr = JSONArray(prefs.getString("conversations", "[]"))
        val out = mutableListOf<Conversation>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val ms = o.getJSONArray("m")
            val list = MutableList(ms.length()) { k -> ms.getJSONObject(k).let { Message(it.getBoolean("u"), it.getString("t")) } }
            out.add(Conversation(o.getString("id"), o.getString("title"), o.getLong("at"), list))
        }
        return out.sortedByDescending { it.updated }.toMutableList()
    }

    fun save(c: Conversation) {
        val list = all().filter { it.id != c.id }.toMutableList()
        if (c.messages.isNotEmpty()) list.add(0, c)
        write(list)
    }

    fun delete(id: String) = write(all().filter { it.id != id })

    private fun write(list: List<Conversation>) {
        val arr = JSONArray()
        for (c in list.take(40)) {
            val ms = JSONArray()
            c.messages.forEach { ms.put(JSONObject().put("u", it.fromUser).put("t", it.text)) }
            arr.put(JSONObject().put("id", c.id).put("title", c.title).put("at", c.updated).put("m", ms))
        }
        prefs.edit().putString("conversations", arr.toString()).apply()
    }

    companion object {
        fun fresh() = Conversation(UUID.randomUUID().toString(), "Nouvelle conversation", System.currentTimeMillis(), mutableListOf())
    }
}

/**
 * Réponses de Sōma en attendant son modèle local (petit modèle affiné sur la tour, à venir).
 * Honnête : Sōma dit ce qu'il sait faire aujourd'hui.
 */
object Brain {
    private fun norm(s: String) = Normalizer.normalize(s.lowercase(Locale.FRENCH), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "")

    private val answers = listOf(
        listOf("bonjour", "salut", "hello", "coucou", "yo") to "Salut ! Je suis Sōma, l'assistant de MirAi. Mon modèle n'est pas encore installé, mais je suis déjà là, au bouton latéral.",
        listOf("qui es", "c'est quoi soma", "tu es qui", "soma") to "Je suis Sōma, l'assistant intégré à MirAi. Je tourne sur le téléphone, sans internet : tes conversations restent ici.",
        listOf("station", "bureau", "ordinateur", "pc", "mac") to "Le Mode Station affiche le bureau du téléphone sur ton Mac ou ton PC, en fenêtres, en Wi‑Fi local ou par câble. Jamais par internet.",
        listOf("dot", "dynamic") to "Le Dynamic Dot, c'est le point autour de la caméra : il s'étire pour la musique, les appels, les minuteurs et Face ID.",
        listOf("verre", "liquid", "drop") to "Liquid Drop rend les volets en verre : le fond reste visible, flouté en direct.",
        listOf("donnee", "prive", "internet", "cloud") to "Rien ne quitte le téléphone : pas de serveur, pas de compte. Les conversations sont gardées ici, et tu peux les effacer depuis le menu.",
        listOf("heure") to "Il est ${SimpleDateFormat("HH:mm", Locale.FRENCH).format(Date())}.",
        listOf("merci") to "Avec plaisir.",
    )

    fun reply(q: String): String {
        val n = norm(q)
        for ((keys, a) in answers) if (keys.any { n.contains(it) }) {
            return if (keys.contains("heure")) "Il est ${SimpleDateFormat("HH:mm", Locale.FRENCH).format(Date())}." else a
        }
        return "Je n'ai pas encore mon modèle pour répondre à ça. Il arrive bientôt : un petit modèle qui tournera directement sur le téléphone."
    }

    val suggestions = listOf("Qui es-tu ?", "Le Mode Station", "Mes données", "Quelle heure ?")
}
