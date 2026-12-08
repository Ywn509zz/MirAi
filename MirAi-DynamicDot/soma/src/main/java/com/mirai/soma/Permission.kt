package com.mirai.soma

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.util.Log

/**
 * Demandes d'autorisation de Sōma, faites par Android lui-même : une activité invisible demande
 * l'autorisation « Appareils à proximité », puis la fenêtre système « Activer le Bluetooth ? ».
 * Rien n'est accordé ni changé sans que l'utilisateur touche « Autoriser ».
 */
object Permission {
    const val BT_ON = "bt_on"
    const val BT_OFF = "bt_off"

    fun run(c: Context, what: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            c.startActivity(Intent(c, PermissionActivity::class.java).putExtra("what", what)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }
}

class PermissionActivity : Activity() {
    private val what get() = intent.getStringExtra("what").orEmpty()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (b != null) return
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
        else proceed()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (res.firstOrNull() == PackageManager.PERMISSION_GRANTED) proceed() else finish()
    }

    private fun proceed() {
        val i = when (what) {
            Permission.BT_ON -> Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            // action système non publiée mais présente dans les Réglages d'Android : même fenêtre, pour couper
            Permission.BT_OFF -> Intent("android.bluetooth.adapter.action.REQUEST_DISABLE")
            else -> { finish(); return }
        }
        try {
            @Suppress("DEPRECATION") startActivityForResult(i, 2)
        } catch (t: Throwable) {
            Log.w("Soma", "fenêtre Bluetooth indisponible : $t")
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) { finish() }
}
