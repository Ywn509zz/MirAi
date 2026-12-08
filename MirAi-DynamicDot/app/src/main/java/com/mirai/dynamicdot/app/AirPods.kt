package com.mirai.dynamicdot.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.mirai.dynamicdot.R

/**
 * AirPods côté app : l'interface système (module) tient le canal de contrôle et envoie son état ici,
 * pour la page des Paramètres et le bouton du centre de contrôle. Les ordres repartent vers elle.
 */
object AirPods {
    data class State(
        val up: Boolean = false, val name: String = "AirPods",
        val left: Int = -1, val right: Int = -1, val case: Int = -1,
        val mode: Int = 0, val spatial: Boolean = false,
    )

    val listeners = LinkedHashSet<(State) -> Unit>()

    fun load(c: Context): State {
        val p = c.getSharedPreferences("airpods", Context.MODE_PRIVATE)
        return State(p.getBoolean("up", false), p.getString("name", "AirPods") ?: "AirPods",
            p.getInt("left", -1), p.getInt("right", -1), p.getInt("case", -1), p.getInt("mode", 0), p.getBoolean("spatial", false))
    }

    fun save(c: Context, s: State) {
        c.getSharedPreferences("airpods", Context.MODE_PRIVATE).edit()
            .putBoolean("up", s.up).putString("name", s.name).putInt("left", s.left).putInt("right", s.right)
            .putInt("case", s.case).putInt("mode", s.mode).putBoolean("spatial", s.spatial).apply()
        listeners.toList().forEach { it(s) }
        try { TileService.requestListeningState(c, ComponentName(c, AirPodsTile::class.java)) } catch (_: Throwable) {}
    }

    fun command(c: Context, what: String, extras: Intent.() -> Unit = {}) {
        c.sendBroadcast(Intent("com.mirai.dynamicdot.action.CONTROL").setPackage("com.android.systemui")
            .putExtra("what", what).apply(extras))
    }

    fun setMode(c: Context, m: Int) {
        save(c, load(c).copy(mode = m))
        command(c, "airpods_mode") { putExtra("mode", m) }
    }

    fun modeName(m: Int) = when (m) {
        1 -> "Désactivé"; 2 -> "Réduction du bruit"; 3 -> "Transparence"; 4 -> "Adaptatif"; else -> "—"
    }

    /** Cycle du bouton : réduction du bruit → transparence → adaptatif → … (comme l'appui long sur l'écouteur). */
    fun next(m: Int) = when (m) { 2 -> 3; 3 -> 4; else -> 2 }
}

/** Reçoit l'état envoyé par l'interface système. */
class AirPodsStateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        AirPods.save(c, AirPods.State(
            up = i.getBooleanExtra("up", false), name = i.getStringExtra("name") ?: "AirPods",
            left = i.getIntExtra("left", -1), right = i.getIntExtra("right", -1), case = i.getIntExtra("case", -1),
            mode = i.getIntExtra("mode", 0), spatial = i.getBooleanExtra("spatial", false),
        ))
    }
}

/** Bouton « AirPods » du centre de contrôle One UI : touche = mode suivant, appui long = réglages. */
class AirPodsTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        AirPods.command(this, "airpods_state")
        refresh()
    }

    override fun onClick() {
        val s = AirPods.load(this)
        if (!s.up) { refresh(); return }
        AirPods.setMode(this, AirPods.next(s.mode))
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        val s = AirPods.load(this)
        t.label = if (s.up) AirPods.modeName(s.mode) else "AirPods"
        t.subtitle = if (!s.up) "Non connectés" else listOf(s.left, s.right).filter { it >= 0 }.minOrNull()?.let { "${s.name} · $it %" } ?: s.name
        t.state = if (!s.up) Tile.STATE_UNAVAILABLE else if (s.mode in 2..4) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.icon = Icon.createWithResource(this, R.drawable.ic_airpods)
        t.updateTile()
    }
}
