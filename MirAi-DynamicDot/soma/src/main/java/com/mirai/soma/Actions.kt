package com.mirai.soma

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import android.util.Log
import java.text.Normalizer
import java.util.Locale

private val MARKS = Regex("\\p{M}")

/** Minuscules sans accents (NFD puis retrait des diacritiques) : partagée par Actions et Brain. */
internal fun foldAccents(s: String, locale: Locale): String =
    Normalizer.normalize(s.lowercase(locale), Normalizer.Form.NFD).replace(MARKS, "")

/**
 * Ce que Sōma sait faire sur le téléphone. Les demandes sont reconnues par des règles en français
 * (plus fiable qu'un petit modèle qui choisirait seul) ; tout le reste part au modèle de langage.
 *
 * Aucune commande système : seulement les API d'Android. Quand il faut une autorisation, Sōma la demande
 * (fenêtre du système « Activer le Bluetooth ? », accès Ne pas déranger, modification des réglages…).
 * Ce qu'Android réserve à l'utilisateur (Wi‑Fi, données mobiles, NFC) s'ouvre dans le panneau du système,
 * où il suffit de toucher l'interrupteur.
 */
object Actions {
    private const val TAG = "Soma"

    private val ON = Regex("\\b(active|activer|allume|allumer|mets|mettre|met|lance|lancer|demarre|demarrer|ouvre|ouvrir|branche|enclenche)\\b")
    private val OFF = Regex("\\b(desactive|desactiver|eteins|eteindre|eteint|coupe|couper|arrete|arreter|stoppe|ferme|fermer|enleve|retire|debranche)\\b")
    private val ASK = Regex("(\\?|\\best[- ]ce\\b|\\best[- ]il\\b|\\best[- ]elle\\b|\\bquel(le)?\\b|\\bcombien\\b)")

    private val REQUEST = Regex("\\b(peux[- ]tu|tu peux|pourrais[- ]tu|tu pourrais|stp|s'il te plait)\\b")

    // Expressions compilées une seule fois (et non à chaque question)
    private val OPEN = Regex("\\b(ouvre|ouvrir|lance|lancer|demarre)\\b")
    private val PERCENT = Regex("(\\d{1,3})\\s*(%|pour ?cent)?")
    private val HOURS = Regex("(\\d+)\\s*(h|heures?)\\b")
    private val MINUTES = Regex("(\\d+)\\s*(min|minutes?|mn)\\b")
    private val SECONDS = Regex("(\\d+)\\s*(s|sec|secondes?)\\b")
    private val NUMBER = Regex("\\b(\\d+)\\b")
    private val CLOCK = Regex("(\\d{1,2})\\s*(h|:|heures?)\\s*(\\d{2})?")
    private val APP_PREFIX = Regex(".*\\b(ouvre|ouvrir|lance|lancer|demarre)\\b\\s*(moi\\s+)?(l'|le |la |les |l |mon |ma |mes |app |l'app |l'application |application )*")
    private val SPACES = Regex("\\s+")

    /** Réponse de Sōma si la demande est une action (faite, ou autorisation demandée), sinon null. */
    fun handle(c: Context, question: String): String? {
        val q = norm(question)
        // « est-ce que le Bluetooth est activé ? » est une question, « tu peux activer le Bluetooth ? » une demande
        val ask = ASK.containsMatchIn(q) && !REQUEST.containsMatchIn(q)
        val on = !ask && ON.containsMatchIn(q)
        val off = !ask && OFF.containsMatchIn(q)
        fun want(): Boolean? = when { off -> false; on -> true; else -> null }
        return try {
            when {
                has(q, "bluetooth") -> bluetooth(c, want())
                has(q, "wifi", "wi-fi", "wi fi") -> wifi(c, want())
                has(q, "mode avion") && (on || off) -> page(c, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), "Voilà le mode avion, touche l'interrupteur.")
                has(q, "donnees mobiles", "donnees cellulaires", "la 4g", "la 5g") && (on || off) ->
                    page(c, Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY), "Voilà les données mobiles, touche l'interrupteur.")
                has(q, "nfc") && (on || off) -> page(c, Intent(Settings.Panel.ACTION_NFC), "Voilà le NFC, touche l'interrupteur.")
                has(q, "localisation", "gps") && (on || off) -> page(c, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), "Voilà la localisation, touche l'interrupteur.")
                has(q, "ne pas deranger", "mode concentration") -> dnd(c, want())
                has(q, "rotation") && (on || off) -> writeSetting(c, "Rotation automatique ${if (on && !off) "activée" else "désactivée"}.") {
                    Settings.System.putInt(c.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (off) 0 else 1)
                }
                has(q, "lampe", "torche", "flash") && (on || off) -> torch(c, !off)
                has(q, "luminosite", "lumineux", "plus clair", "moins clair", "plus sombre") -> brightness(c, q)
                has(q, "transparence") -> pods(c, 3, "Transparence")
                has(q, "reduction de bruit", "reduction du bruit") -> pods(c, if (off) 1 else 2, if (off) "Réduction du bruit coupée" else "Réduction du bruit")
                has(q, "mode adaptatif", "audio adaptatif") -> pods(c, 4, "Mode adaptatif")
                has(q, "vibreur", "vibration") && !ask -> ringer(c, AudioManager.RINGER_MODE_VIBRATE, "Mode vibreur")
                has(q, "silencieux", "mode silence") && !ask -> ringer(c, AudioManager.RINGER_MODE_SILENT, "Mode silencieux")
                has(q, "sonnerie", "mode sonore") && (on || off) -> ringer(c, if (off) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL, if (off) "Mode vibreur" else "Sonnerie activée")
                has(q, "volume", "le son", "plus fort", "moins fort") -> volume(c, q)
                has(q, "minuteur", "timer", "compte a rebours") && !ask -> timer(c, q)
                has(q, "reveil", "alarme", "reveille") && !ask -> alarm(c, q)
                has(q, "batterie") -> battery(c)
                OPEN.containsMatchIn(q) -> openApp(c, q)
                else -> null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "action impossible", t)
            "Je n'ai pas réussi à le faire (${t.message ?: t.javaClass.simpleName})."
        }
    }

    // ------------------------------------------------------------------ réglages

    @SuppressLint("MissingPermission")
    private fun bluetooth(c: Context, want: Boolean?): String? {
        val a = c.getSystemService(BluetoothManager::class.java)?.adapter ?: return "Ce téléphone n'a pas de Bluetooth."
        val now = a.isEnabled
        if (want == null) return if (now) "Le Bluetooth est activé." else "Le Bluetooth est désactivé."
        if (want == now) return if (now) "Le Bluetooth est déjà activé." else "Le Bluetooth est déjà coupé."
        // Android demande lui-même : « Sōma souhaite activer le Bluetooth » (il faut d'abord l'autorisation Appareils à proximité)
        Permission.run(c, if (want) Permission.BT_ON else Permission.BT_OFF)
        return if (want) "Je demande à activer le Bluetooth : accepte la fenêtre." else "Je demande à couper le Bluetooth : accepte la fenêtre."
    }

    private fun wifi(c: Context, want: Boolean?): String? {
        val now = c.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
        if (want == null) return if (now) "Le Wi‑Fi est activé." else "Le Wi‑Fi est désactivé."
        if (want == now) return if (now) "Le Wi‑Fi est déjà activé." else "Le Wi‑Fi est déjà coupé."
        // Android ne laisse plus les apps changer le Wi‑Fi : on ouvre son panneau
        return page(c, Intent(Settings.Panel.ACTION_WIFI), "Voilà le Wi‑Fi, touche l'interrupteur.")
    }

    private fun dnd(c: Context, want: Boolean?): String? {
        val nm = c.getSystemService(android.app.NotificationManager::class.java)
        val now = nm.currentInterruptionFilter > android.app.NotificationManager.INTERRUPTION_FILTER_ALL
        if (want == null) return if (now) "Ne pas déranger est activé." else "Ne pas déranger est désactivé."
        if (!nm.isNotificationPolicyAccessGranted) {
            page(c, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "")
            return "J'ai besoin de ton autorisation : active Sōma dans la liste, puis redemande-moi."
        }
        nm.setInterruptionFilter(if (want) android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY else android.app.NotificationManager.INTERRUPTION_FILTER_ALL)
        return "Ne pas déranger ${if (want) "activé" else "désactivé"}."
    }

    /** Réglages système (rotation, luminosité) : autorisation « Modifier les paramètres système ». */
    private fun writeSetting(c: Context, done: String, block: () -> Unit): String {
        if (!Settings.System.canWrite(c)) {
            page(c, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:${c.packageName}")), "")
            return "J'ai besoin de ton autorisation pour modifier les réglages : active-la, puis redemande-moi."
        }
        block()
        return done
    }

    private fun torch(c: Context, on: Boolean): String {
        val cm = c.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return "Je ne trouve pas de lampe sur ce téléphone."
        cm.setTorchMode(id, on)
        return if (on) "Lampe allumée." else "Lampe éteinte."
    }

    private fun brightness(c: Context, q: String): String {
        val r = c.contentResolver
        val pct = PERCENT.find(q)?.groupValues?.get(1)?.toIntOrNull()
        val cur = try { Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS) } catch (_: Throwable) { 128 }
        val target = when {
            pct != null -> (pct.coerceIn(1, 100) * 255 / 100)
            has(q, "plus clair", "monte", "augmente", "plus lumineux") -> (cur + 50).coerceAtMost(255)
            has(q, "moins", "baisse", "diminue", "plus sombre") -> (cur - 50).coerceAtLeast(5)
            else -> return "La luminosité est à ${cur * 100 / 255} %."
        }
        return writeSetting(c, "Luminosité à ${target * 100 / 255} %.") {
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, target)
        }
    }

    private fun ringer(c: Context, mode: Int, label: String): String {
        val am = c.getSystemService(AudioManager::class.java)
        try { am.ringerMode = mode } catch (_: SecurityException) {
            // le mode silencieux passe par Ne pas déranger : il faut l'accès
            page(c, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "")
            return "J'ai besoin de ton autorisation : active Sōma dans la liste, puis redemande-moi."
        }
        return "$label."
    }

    private fun volume(c: Context, q: String): String {
        val am = c.getSystemService(AudioManager::class.java)
        val s = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(s)
        val pct = PERCENT.find(q)?.groupValues?.get(1)?.toIntOrNull()
        val cur = am.getStreamVolume(s)
        val v = when {
            pct != null -> pct.coerceIn(0, 100) * max / 100
            has(q, "coupe le son", "muet", "sans le son") -> 0
            has(q, "monte", "plus fort", "augmente", "plus haut") -> (cur + max / 5).coerceAtMost(max)
            has(q, "baisse", "moins fort", "diminue", "plus bas") -> (cur - max / 5).coerceAtLeast(0)
            else -> return "Le volume est à ${cur * 100 / max} %."
        }
        am.setStreamVolume(s, v, AudioManager.FLAG_SHOW_UI)
        return if (v == 0) "Son coupé." else "Volume à ${v * 100 / max} %."
    }

    private fun battery(c: Context): String {
        val bm = c.getSystemService(BatteryManager::class.java)
        val lvl = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (bm.isCharging) "Batterie à $lvl %, en charge." else "Batterie à $lvl %."
    }

    /** Ouvre un panneau ou une page des réglages (sur le fil principal). */
    private fun page(c: Context, i: Intent, reply: String): String {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (t: Throwable) { Log.w(TAG, "page indisponible : $t") }
        }
        return reply
    }

    // ------------------------------------------------------------------ horloge

    private fun timer(c: Context, q: String): String {
        var sec = 0
        HOURS.find(q)?.let { sec += it.groupValues[1].toInt() * 3600 }
        MINUTES.find(q)?.let { sec += it.groupValues[1].toInt() * 60 }
        SECONDS.find(q)?.let { sec += it.groupValues[1].toInt() }
        if (sec == 0) NUMBER.find(q)?.let { sec = it.groupValues[1].toInt() * 60 }
        if (sec == 0) return "Combien de temps ? Par exemple : « minuteur de 5 minutes »."
        c.startActivity(Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, sec).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Sōma").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val m = sec / 60; val s = sec % 60
        return "Minuteur lancé : " + listOfNotNull(m.takeIf { it > 0 }?.let { "$it min" }, s.takeIf { it > 0 }?.let { "$it s" }).joinToString(" ") + "."
    }

    private fun alarm(c: Context, q: String): String {
        val m = CLOCK.find(q) ?: return "À quelle heure ? Par exemple : « réveil à 7 h 30 »."
        val h = m.groupValues[1].toInt().coerceIn(0, 23)
        val min = m.groupValues[3].toIntOrNull()?.coerceIn(0, 59) ?: 0
        c.startActivity(Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, min)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).putExtra(AlarmClock.EXTRA_MESSAGE, "Sōma")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Réveil réglé à $h h ${"%02d".format(min)}."
    }

    // ------------------------------------------------------------------ apps, AirPods

    private fun openApp(c: Context, q: String): String? {
        val name = q.replace(APP_PREFIX, "").trim().trimEnd('.', '!', '?')
        if (name.isEmpty()) return null
        val pm = c.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val best = apps.map { it to norm(it.loadLabel(pm).toString()) }
            .filter { (_, l) -> l == name || l.startsWith(name) || name.startsWith(l) || l.contains(name) }
            .minByOrNull { (_, l) -> if (l == name) 0 else l.length }
            ?: return null // pas une app : on laisse le modèle répondre
        val ai = best.first.activityInfo
        c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(ai.packageName, ai.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "J'ouvre ${best.first.loadLabel(pm)}."
    }

    private fun pods(c: Context, mode: Int, label: String): String {
        DotLink.broadcast(c) { putExtra("what", "airpods_mode").putExtra("mode", mode) }
        return "$label sur les AirPods."
    }

    // ------------------------------------------------------------------ outils

    private fun has(q: String, vararg w: String) = w.any { q.contains(it) }

    // lowercase() de Kotlin = Locale.ROOT : on garde exactement la même conversion qu'avant
    private fun norm(s: String) = foldAccents(s, Locale.ROOT).replace('’', '\'').replace(SPACES, " ").trim()
}
