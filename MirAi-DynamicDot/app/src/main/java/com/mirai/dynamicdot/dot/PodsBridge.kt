package com.mirai.dynamicdot.dot

/**
 * État des AirPods partagé dans SystemUI, entre le Dot (qui tient le canal) et le centre de contrôle MirAi.
 * Tout se passe sur le fil principal.
 */
object PodsBridge {
    var up = false; private set
    var mode = 0; private set
    var battery = -1; private set
    var spatial = false; private set
    var setMode: (Int) -> Unit = {}
    var setSpatial: (Boolean) -> Unit = {}
    var openPanel: () -> Unit = {}
    val listeners = LinkedHashSet<() -> Unit>()

    fun update(up: Boolean, mode: Int, battery: Int, spatial: Boolean) {
        if (up == this.up && mode == this.mode && battery == this.battery && spatial == this.spatial) return
        this.up = up; this.mode = mode; this.battery = battery; this.spatial = spatial
        listeners.toList().forEach { it() }
    }

    fun modeName(m: Int) = when (m) {
        1 -> "Désactivé"; 2 -> "Réduction du bruit"; 3 -> "Transparence"; 4 -> "Adaptatif"; else -> "AirPods"
    }
}
