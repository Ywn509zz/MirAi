package com.mirai.dynamicdot.dot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import java.nio.ByteBuffer

/**
 * Canal de contrôle des AirPods : protocole AACP d'Apple sur L2CAP (PSM 0x1001).
 * Repris de LibrePods (GPL-3.0) : batterie de chaque écouteur et du boîtier, mode d'écoute
 * (désactivé, réduction du bruit, transparence, adaptatif), détection d'oreille, passage entre appareils.
 *
 * Android refuse ce canal sans le correctif natif chargé dans com.android.bluetooth (cpp/mirai_bt.cpp) :
 * cocher « Bluetooth » dans la portée du module (Vector), puis redémarrer le Bluetooth.
 */
@SuppressLint("MissingPermission")
class AirPodsLink(
    private val adapter: BluetoothAdapter,
    private val localMac: String,
    private val main: Handler,
    private val l: Listener,
) {
    interface Listener {
        fun onLink(up: Boolean, error: String?)
        fun onBattery(b: Battery)
        fun onMode(mode: Int)
        /** Pour chaque écouteur : 0 dans l'oreille, 1 hors de l'oreille, 2 dans le boîtier. */
        fun onEar(primary: Int, secondary: Int)
        /** Un autre appareil (iPhone, Mac…) vient de prendre les AirPods. */
        fun onTakenBy(name: String)
    }

    /** Pourcentages (-1 inconnu) et charge en cours. */
    data class Battery(
        val left: Int, val right: Int, val case: Int,
        val leftCharging: Boolean, val rightCharging: Boolean, val caseCharging: Boolean,
    ) {
        /** Le plus bas des deux écouteurs connus (ce qu'affiche l'iPhone dans la pilule). */
        val buds: Int get() = listOf(left, right).filter { it >= 0 }.minOrNull() ?: -1
    }

    @Volatile var device: BluetoothDevice? = null; private set
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile var mode = 0; private set
    @Volatile private var others = listOf<String>()
    private val io = Handler(HandlerThread("MiraiPods").apply { start() }.looper)

    val up: Boolean get() = socket?.isConnected == true

    fun connect(dev: BluetoothDevice) { io.post { open(dev) } }

    fun close() {
        val s = socket
        socket = null
        try { s?.close() } catch (_: Throwable) {}
    }

    /** 1 désactivé, 2 réduction du bruit, 3 transparence, 4 adaptatif. */
    fun setMode(m: Int) = io.post { val ok = control(0x0D, m); log("AirPods : mode $m demandé (${if (ok) "envoyé" else "échec"})"); if (ok) mode = m }

    /** Reprendre les AirPods sur ce téléphone (ils étaient sur l'iPhone ou le Mac). */
    fun takeOver() = io.post {
        control(0x06, 1)
        for (mac in others) {
            send(mediaInfo(mac))
            send(hijack(mac))
        }
    }

    // ------------------------------------------------------------------ connexion

    private fun open(dev: BluetoothDevice) {
        if (up && device == dev) return
        close()
        val s = try { createSocket(dev) } catch (t: Throwable) {
            main.post { l.onLink(false, "canal indisponible : ${t.message ?: t}") }; return
        }
        // connect() peut bloquer longtemps si le correctif n'est pas actif : on coupe au bout de 6 s
        val guard = Runnable { try { s.close() } catch (_: Throwable) {} }
        main.postDelayed(guard, 6000)
        try {
            s.connect()
        } catch (t: Throwable) {
            main.removeCallbacks(guard)
            // connect() raté ne ferme pas le socket lui-même : sinon le descripteur reste ouvert dans SystemUI
            try { s.close() } catch (_: Throwable) {}
            main.post { l.onLink(false, t.message ?: t.toString()) }
            return
        }
        main.removeCallbacks(guard)
        socket = s
        device = dev
        send(HANDSHAKE)
        Thread.sleep(80)
        send(HEADER + byteArrayOf(0x4D, 0x00, 0xD7.toByte(), 0, 0, 0, 0, 0, 0, 0)) // fonctions annoncées
        send(HEADER + byteArrayOf(0x0F, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())) // notifications
        main.post { l.onLink(true, null) }
        // la lecture bloque : son propre fil, pour que les commandes (mode, reprise) partent tout de suite
        Thread({ read(s) }, "MiraiPodsRead").start()
    }

    private fun read(s: BluetoothSocket) {
        val buf = ByteArray(4096)
        try {
            val input = s.inputStream
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                try { parse(buf.copyOf(n)) } catch (t: Throwable) { log("AirPods : paquet illisible ($t)") }
            }
        } catch (_: Throwable) {}
        if (socket === s) {
            socket = null
            main.post { l.onLink(false, null) }
        }
    }

    private fun send(p: ByteArray): Boolean = try {
        socket?.outputStream?.let { it.write(p); it.flush(); true } ?: false
    } catch (t: Throwable) { log("AirPods : envoi impossible ($t)"); false }

    private fun control(id: Int, v: Int): Boolean =
        send(HEADER + byteArrayOf(0x09, 0x00, id.toByte(), v.toByte(), 0, 0, 0))

    // ------------------------------------------------------------------ lecture

    private fun parse(p: ByteArray) {
        if (p.size < 6 || p[0].toInt() != 0x04 || p[2].toInt() != 0x04) return
        when (p[4].toInt() and 0xFF) {
            0x04 -> { // batterie : [type][01][niveau][état][01] par élément
                val n = p[6].toInt()
                var left = -1; var right = -1; var case = -1
                var lc = false; var rc = false; var cc = false
                for (i in 0 until n) {
                    val o = 7 + i * 5
                    if (o + 3 >= p.size) break
                    val type = p[o].toInt(); val lvl = p[o + 2].toInt(); val st = p[o + 3].toInt()
                    val level = if (st == 4 || lvl !in 0..100) -1 else lvl
                    when (type) {
                        4 -> { left = level; lc = st == 1 }
                        2 -> { right = level; rc = st == 1 }
                        8 -> { case = level; cc = st == 1 }
                    }
                }
                val b = Battery(left, right, case, lc, rc, cc)
                main.post { l.onBattery(b) }
            }
            0x09 -> if (p.size >= 8) { // réglage modifié (par l'écouteur ou par nous)
                dlog("AirPods : réglage %02X = %02X".format(p[6], p[7]))
                if (p[6].toInt() == 0x0D) {
                    log("AirPods : mode actuel ${p[7].toInt()}")
                    val m = p[7].toInt()
                    mode = m
                    main.post { l.onMode(m) }
                }
            }
            0x06 -> if (p.size >= 8) {
                val a = p[6].toInt(); val b = p[7].toInt()
                main.post { l.onEar(a, b) }
            }
            0x2E -> if (p.size > 9) { // appareils connectés aux AirPods
                val count = p[8].toInt()
                val list = ArrayList<String>()
                var o = 9
                repeat(count) {
                    if (o + 8 > p.size) return@repeat
                    list += p.sliceArray(o until o + 6).joinToString(":") { "%02X".format(it) }
                    o += 8
                }
                others = list.filter { !it.equals(localMac, ignoreCase = true) }
            }
            0x11 -> { // routage intelligent : un autre appareil prend la main
                val txt = String(p, Charsets.ISO_8859_1)
                if (txt.contains("SetOwnershipToFalse")) {
                    val who = when {
                        "iPad" in txt -> "iPad"; "Mac" in txt -> "Mac"; else -> "iPhone"
                    }
                    main.post { l.onTakenBy(who) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ paquets (d'après LibrePods)

    private fun macBytes(mac: String) = mac.split(":").map { it.toInt(16).toByte() }.toByteArray().reversedArray()

    private fun mediaInfo(target: String): ByteArray {
        val b = ByteBuffer.allocate(138)
        b.put(macBytes(target)); b.put(byteArrayOf(0x82.toByte(), 0x00)); b.put(byteArrayOf(0x01, 0xE5.toByte(), 0x4A))
        b.put("PlayingApp".toByteArray()); b.put(0x56); b.put("com.google.ios.youtube".toByteArray())
        b.put(0x52); b.put("HostStreamingState".toByteArray()); b.put(0x42); b.put("YES".toByteArray())
        b.put(0x49); b.put("btAddress".toByteArray()); b.put(0x51); b.put(localMac.toByteArray())
        b.put("btName".toByteArray()); b.put(0x47); b.put("Android".toByteArray())
        b.put(0x58); b.put("otherDevice".toByteArray()); b.put("AudioCategory".toByteArray()); b.put(byteArrayOf(0x31, 0x2D, 0x01))
        return HEADER + byteArrayOf(0x10, 0x00) + b.array()
    }

    private fun hijack(target: String): ByteArray {
        val b = ByteBuffer.allocate(106)
        b.put(macBytes(target)); b.put(byteArrayOf(0x62, 0x00)); b.put(byteArrayOf(0x01, 0xE5.toByte())); b.put(0x4A)
        b.put("localscore".toByteArray()); b.put(byteArrayOf(0x30, 0x64)); b.put(0x46); b.put("reason".toByteArray())
        b.put(0x48); b.put("Hijackv2".toByteArray()); b.put(0x51); b.put("audioRoutingScore".toByteArray())
        b.put(byteArrayOf(0x31, 0x2D, 0x01, 0x5F)); b.put("audioRoutingSetOwnershipToFalse".toByteArray()); b.put(0x01)
        b.put(0x4B); b.put("remotescore".toByteArray()); b.put(0xA5.toByte())
        return HEADER + byteArrayOf(0x10, 0x00) + b.array()
    }

    /** BluetoothSocket L2CAP : constructeur caché, sa signature change selon la version d'Android. */
    private fun createSocket(dev: BluetoothDevice): BluetoothSocket {
        val uuid = ParcelUuid.fromString(AACP_UUID)
        val specs = listOf(
            arrayOf<Any>(adapter, dev, 3, true, true, PSM, uuid),
            arrayOf<Any>(dev, 3, true, true, PSM, uuid),
            arrayOf<Any>(dev, 3, 1, true, true, PSM, uuid),
            arrayOf<Any>(3, 1, true, true, dev, PSM, uuid),
            arrayOf<Any>(3, true, true, dev, PSM, uuid),
        )
        var last: Throwable? = null
        for (args in specs) {
            try {
                val types = args.map { a ->
                    when (a) {
                        is Int -> Int::class.javaPrimitiveType!!
                        is Boolean -> Boolean::class.javaPrimitiveType!!
                        is BluetoothAdapter -> BluetoothAdapter::class.java
                        is BluetoothDevice -> BluetoothDevice::class.java
                        else -> a.javaClass
                    }
                }.toTypedArray()
                val c = BluetoothSocket::class.java.getDeclaredConstructor(*types)
                c.isAccessible = true
                return c.newInstance(*args)
            } catch (t: Throwable) { last = t }
        }
        throw last ?: IllegalStateException("aucun constructeur")
    }

    companion object {
        const val PSM = 0x1001
        const val AACP_UUID = "74ec2172-0bad-4d01-8f77-997b2be0722a"
        private val HEADER = byteArrayOf(0x04, 0x00, 0x04, 0x00)
        private val HANDSHAKE = byteArrayOf(0x00, 0x00, 0x04, 0x00, 0x01, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)

        fun isAirPods(d: BluetoothDevice): Boolean = try {
            d.uuids?.any { it.toString().equals(AACP_UUID, true) } == true || (d.name ?: "").contains("AirPods", true)
        } catch (_: Throwable) { false }
    }
}
