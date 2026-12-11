package com.mirai.dynamicdot.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

/**
 * Balise du boîtier des AirPods, cherchée par l'app MirAi pour le Dot.
 * L'app déclare « Appareils à proximité » sans localisation (neverForLocation) : Android la laisse
 * chercher même localisation coupée, ce que SystemUI ne peut pas. Le système fait le scan lui-même
 * (filtré, peu gourmand) et réveille ce récepteur à chaque balise, qui la transmet au Dot.
 *
 * L'interface système demande le scan à l'allumage de l'écran et l'arrête à l'extinction.
 */
object CaseBeacon {
    const val ACTION_SCAN = "com.mirai.dynamicdot.action.CASE_SCAN"
    const val ACTION_RESULT = "com.mirai.dynamicdot.action.CASE_RESULT"

    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    private fun pending(c: Context) = PendingIntent.getBroadcast(c, 7,
        Intent(c, CaseResultReceiver::class.java).setAction(ACTION_RESULT),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

    private fun scanner(c: Context): BluetoothLeScanner? =
        try { c.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner } catch (_: Throwable) { null }

    @SuppressLint("MissingPermission")
    fun set(c: Context, on: Boolean) {
        if (!allowed(c)) { if (on) Log.i("MiraiDot", "balise du boîtier : autorisation « Appareils à proximité » manquante"); return }
        val s = scanner(c) ?: return
        try {
            if (on) {
                val filter = ScanFilter.Builder()
                    .setManufacturerData(0x004C, byteArrayOf(0x07), byteArrayOf(0xFF.toByte())).build()
                val set = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
                // Un scan lancé avant un redémarrage de SystemUI survit (PendingIntent) : on l'arrête d'abord
                // pour ne jamais en avoir deux (sans effet s'il n'y en a pas)
                try { s.stopScan(pending(c)) } catch (_: Throwable) {}
                val r = s.startScan(listOf(filter), set, pending(c))
                Log.i("MiraiDot", "balise du boîtier : scan démarré par l'app (code $r)")
            } else s.stopScan(pending(c))
        } catch (t: Throwable) { Log.w("MiraiDot", "balise du boîtier : scan impossible ($t)") }
    }
}

/** Demande de l'interface système : chercher (écran allumé) ou arrêter. */
class CaseScanReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == CaseBeacon.ACTION_SCAN) CaseBeacon.set(c, i.getBooleanExtra("on", false))
    }
}

/** Balises trouvées par le système : transmises telles quelles au Dot. */
class CaseResultReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        @Suppress("DEPRECATION")
        val list = i.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
        if (list == null) {
            Log.i("MiraiDot", "balise du boîtier : réveil sans résultat (erreur ${i.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)})")
            return
        }
        Log.i("MiraiDot", "balise du boîtier : ${list.size} résultat(s), rssi ${list.joinToString { it.rssi.toString() }}")
        for (r in list) {
            val d = r.scanRecord?.getManufacturerSpecificData(0x004C) ?: continue
            AirPods.command(c, "airpods_beacon") { putExtra("d", d); putExtra("rssi", r.rssi) }
        }
    }
}
