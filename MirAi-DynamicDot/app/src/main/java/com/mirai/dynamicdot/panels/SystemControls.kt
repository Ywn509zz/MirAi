package com.mirai.dynamicdot.panels

import android.app.NotificationManager
import android.app.UiModeManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.TelephonyManager
import android.view.InputDevice
import android.view.KeyEvent
import com.mirai.dynamicdot.dot.log
import de.robv.android.xposed.XposedHelpers
import kotlin.math.pow

/**
 * Commandes du centre de contrôle. Tournent dans SystemUI, qui a les permissions système
 * nécessaires (Wi‑Fi, Bluetooth, mode avion, luminosité…). Chaque commande échoue sans
 * planter : au pire le bouton ne change pas d'état.
 */
class SystemControls(private val c: Context) {

    private val main = Handler(Looper.getMainLooper())
    private fun <T> safe(what: String, def: T, block: () -> T): T =
        try { block() } catch (t: Throwable) { log("commande « $what » impossible : $t"); def }

    // ---------------------------------------------------------------- connexions

    private val wifi get() = c.getSystemService(WifiManager::class.java)
    fun wifiOn() = safe("wifi", false) { wifi.isWifiEnabled }
    @Suppress("DEPRECATION")
    fun setWifi(on: Boolean) = safe("wifi", Unit) { wifi.isWifiEnabled = on }

    private val bt get() = c.getSystemService(BluetoothManager::class.java)?.adapter
    @Suppress("MissingPermission")
    fun bluetoothOn() = safe("bluetooth", false) { bt?.isEnabled == true }
    @Suppress("MissingPermission", "DEPRECATION")
    fun setBluetooth(on: Boolean) = safe("bluetooth", Unit) { if (on) bt?.enable() else bt?.disable() }

    fun airplaneOn() = safe("avion", false) { Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 }
    fun setAirplane(on: Boolean) = safe("avion", Unit) {
        XposedHelpers.callMethod(c.getSystemService(ConnectivityManager::class.java), "setAirplaneMode", on)
    }

    private val tm get() = c.getSystemService(TelephonyManager::class.java)
    fun dataOn() = safe("données", false) { tm.isDataEnabled }
    fun setData(on: Boolean) = safe("données", Unit) {
        tm.setDataEnabledForReason(TelephonyManager.DATA_ENABLED_REASON_USER, on)
    }

    // ---------------------------------------------------------------- raccourcis

    private var torchId: String? = null
    private var torch = false
    private val torchCb = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) { if (id == torchId) torch = enabled }
    }
    init {
        safe("lampe", Unit) {
            val cm = c.getSystemService(CameraManager::class.java)
            torchId = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            cm.registerTorchCallback(torchCb, main)
        }
    }
    fun torchOn() = torch
    fun setTorch(on: Boolean) = safe("lampe", Unit) { torchId?.let { c.getSystemService(CameraManager::class.java).setTorchMode(it, on) } }

    fun rotationOn() = safe("rotation", false) { Settings.System.getInt(c.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1 }
    fun setRotation(on: Boolean) = safe("rotation", Unit) { Settings.System.putInt(c.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0) }

    private val nm get() = c.getSystemService(NotificationManager::class.java)
    fun dndOn() = safe("ne pas déranger", false) { (XposedHelpers.callMethod(nm, "getZenMode") as Int) != 0 }
    fun setDnd(on: Boolean) = safe("ne pas déranger", Unit) {
        XposedHelpers.callMethod(nm, "setZenMode", if (on) 1 else 0, null, "MirAi")
    }

    private val ui get() = c.getSystemService(UiModeManager::class.java)
    fun darkOn() = safe("mode sombre", false) { ui.nightMode == UiModeManager.MODE_NIGHT_YES }
    fun setDark(on: Boolean) = safe("mode sombre", Unit) { XposedHelpers.callMethod(ui, "setNightModeActivated", on) }

    private val lm get() = c.getSystemService(LocationManager::class.java)
    fun locationOn() = safe("localisation", false) { lm.isLocationEnabled }
    fun setLocation(on: Boolean) = safe("localisation", Unit) {
        XposedHelpers.callMethod(lm, "setLocationEnabledForUser", on, Process.myUserHandle())
    }

    private val pm get() = c.getSystemService(PowerManager::class.java)
    fun saverOn() = safe("économie", false) { pm.isPowerSaveMode }
    fun setSaver(on: Boolean) = safe("économie", Unit) { XposedHelpers.callMethod(pm, "setPowerSaveModeEnabled", on) }

    /** Capture d'écran : la touche « impression écran », comme le ferait un clavier. */
    fun screenshot() = safe("capture", Unit) {
        val im = c.getSystemService(Context.INPUT_SERVICE)
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val ev = KeyEvent(now, now, action, KeyEvent.KEYCODE_SYSRQ, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            XposedHelpers.callMethod(im, "injectInputEvent", ev, 0)
        }
    }

    fun launch(i: Intent) = safe("ouvrir", Unit) {
        c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }
    fun openSettings() = launch(Intent(Settings.ACTION_SETTINGS))
    fun openTimer() = launch(Intent(android.provider.AlarmClock.ACTION_SHOW_TIMERS))
    fun openCamera() = launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
    fun openCalculator() = launch(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR))
    fun openWifiSettings() = launch(Intent(Settings.ACTION_WIFI_SETTINGS))
    fun openBluetoothSettings() = launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    // ---------------------------------------------------------------- curseurs

    /** Luminosité perçue 0..1 (courbe gamma : le bas du curseur reste fin). */
    fun brightness(): Float = safe("luminosité", 0.5f) {
        val dm = c.getSystemService(DisplayManager::class.java)
        val b = XposedHelpers.callMethod(dm, "getBrightness", 0) as Float
        b.toDouble().pow(1 / 2.2).toFloat()
    }
    fun setBrightness(level: Float) = safe("luminosité", Unit) {
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val b = level.coerceIn(0.02f, 1f).toDouble().pow(2.2).toFloat()
        XposedHelpers.callMethod(c.getSystemService(DisplayManager::class.java), "setBrightness", 0, b)
    }

    private val audio get() = c.getSystemService(AudioManager::class.java)
    fun volume(): Float = safe("volume", 0.5f) {
        audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    }
    fun setVolume(level: Float) = safe("volume", Unit) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max).toInt().coerceIn(0, max), 0)
    }
}
