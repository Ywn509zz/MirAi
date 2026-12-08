package com.mirai.dynamicdot.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import com.mirai.dynamicdot.R

/** Notifications de test, pour voir le Dot réagir sans vraie musique ni vrai appel. */
object TestFeeds {
    private const val CH_ALERT = "tests"
    private const val CH_MEDIA = "media"
    private const val CH_CALL = "calls"
    private const val CH_TIMER = "timer"

    private const val ID_MEDIA = 10
    private const val ID_CALL = 11
    private const val ID_TIMER = 12
    private const val ID_NOTIF = 13
    private const val ID_ALARM = 14

    const val A_ANSWER = "com.mirai.dynamicdot.ANSWER"
    const val A_DECLINE = "com.mirai.dynamicdot.DECLINE"
    const val A_HANG_UP = "com.mirai.dynamicdot.HANG_UP"
    const val A_STOP_TIMER = "com.mirai.dynamicdot.STOP_TIMER"
    const val A_PLAY = "com.mirai.dynamicdot.PLAY"
    const val A_NEXT = "com.mirai.dynamicdot.NEXT"
    const val A_PREV = "com.mirai.dynamicdot.PREV"
    const val A_REPLY = "com.mirai.dynamicdot.REPLY"
    const val A_STOP_ALARM = "com.mirai.dynamicdot.STOP_ALARM"

    private val tracks = listOf("Lumière lente" to "Aoi", "Marée haute" to "Kiso", "Rin" to "Sōma")
    private var track = 0
    private var playing = false
    private var session: MediaSession? = null
    private val arts = HashMap<Int, Bitmap>()

    private fun nm(c: Context) = c.getSystemService(NotificationManager::class.java)

    fun channels(c: Context) = nm(c).createNotificationChannels(listOf(
        NotificationChannel(CH_ALERT, "Notifications de test", NotificationManager.IMPORTANCE_HIGH),
        NotificationChannel(CH_MEDIA, "Musique de test", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(CH_CALL, "Appels de test", NotificationManager.IMPORTANCE_HIGH),
        NotificationChannel(CH_TIMER, "Minuteur de test", NotificationManager.IMPORTANCE_LOW),
    ))

    private fun pi(c: Context, action: String) = PendingIntent.getBroadcast(
        c, action.hashCode(), Intent(action).setClass(c, TestActionReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun openApp(c: Context) = PendingIntent.getActivity(
        c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    private fun callScreen(c: Context) = PendingIntent.getActivity(
        c, 1, Intent(c, FakeCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE
    )

    /** Message comme ceux des apps de discussion : aperçu, et « Répondre » directement depuis la notification. */
    fun notification(c: Context) {
        val me = Person.Builder().setName("Moi").build()
        val reply = Notification.Action.Builder(null as Icon?, "Répondre", PendingIntent.getBroadcast(c, 77, Intent(A_REPLY).setClass(c, TestActionReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addRemoteInput(android.app.RemoteInput.Builder("reply").setLabel("Répondre").build())
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .build()
        nm(c).notify(ID_NOTIF, Notification.Builder(c, CH_ALERT)
            .setSmallIcon(R.drawable.ic_dot)
            .setContentTitle("Camille")
            .setContentText("On se retrouve à 19h devant le cinéma ?")
            .setStyle(Notification.MessagingStyle(me).addMessage("On se retrouve à 19h devant le cinéma ?", System.currentTimeMillis(), caller()))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openApp(c))
            .addAction(reply)
            .setAutoCancel(true)
            .build())
    }

    /** Réveil qui sonne (plein écran demandé, comme l'Horloge). */
    fun alarm(c: Context) {
        nm(c).notify(ID_ALARM, Notification.Builder(c, CH_CALL)
            .setSmallIcon(R.drawable.ic_dot)
            .setContentTitle("Réveil")
            .setContentText("7:30 · Cours")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(callScreen(c), true)
            .setContentIntent(openApp(c))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "Répéter", pi(c, A_STOP_ALARM)).build())
            .addAction(Notification.Action.Builder(null as Icon?, "Arrêter", pi(c, A_STOP_ALARM)).build())
            .build())
    }

    fun timer(c: Context, seconds: Int) {
        val end = System.currentTimeMillis() + seconds * 1000L
        nm(c).notify(ID_TIMER, Notification.Builder(c, CH_TIMER)
            .setSmallIcon(R.drawable.ic_dot)
            .setContentTitle("Minuteur")
            .setContentText("${seconds / 60} min")
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setWhen(end)
            .setShowWhen(true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_ALARM)
            .setTimeoutAfter(seconds * 1000L)
            .setContentIntent(openApp(c))
            .addAction(Notification.Action.Builder(null as Icon?, "Arrêter", pi(c, A_STOP_TIMER)).build())
            .build())
    }

    private fun caller() = Person.Builder().setName("Camille").setImportant(true).build()

    fun incomingCall(c: Context) {
        nm(c).notify(ID_CALL, Notification.Builder(c, CH_CALL)
            .setSmallIcon(R.drawable.ic_dot)
            .setStyle(Notification.CallStyle.forIncomingCall(caller(), pi(c, A_DECLINE), pi(c, A_ANSWER)))
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(callScreen(c), true)
            .setContentIntent(callScreen(c))
            .setOngoing(true)
            .build())
    }

    fun ongoingCall(c: Context) {
        nm(c).notify(ID_CALL, Notification.Builder(c, CH_CALL)
            .setSmallIcon(R.drawable.ic_dot)
            .setStyle(Notification.CallStyle.forOngoingCall(caller(), pi(c, A_HANG_UP)))
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(callScreen(c), false)
            .setContentIntent(callScreen(c))
            .setUsesChronometer(true)
            .setWhen(System.currentTimeMillis())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build())
    }

    fun endCall(c: Context) = nm(c).cancel(ID_CALL)
    fun stopTimer(c: Context) = nm(c).cancel(ID_TIMER)
    fun stopAlarm(c: Context) = nm(c).cancel(ID_ALARM)
    fun clearMessage(c: Context) = nm(c).cancel(ID_NOTIF)

    fun startMusic(c: Context) {
        val app = c.applicationContext
        val s = session ?: MediaSession(app, "MirAiDotTest").also {
            session = it
            it.setCallback(object : MediaSession.Callback() {
                override fun onPlay() { playing = true; publish(app) }
                override fun onPause() { playing = false; publish(app) }
                override fun onSkipToNext() { track = (track + 1) % tracks.size; publish(app) }
                override fun onSkipToPrevious() { track = (track + tracks.size - 1) % tracks.size; publish(app) }
            })
        }
        s.isActive = true
        playing = true
        publish(app)
    }

    fun control(c: Context, action: String) {
        if (session == null) return
        when (action) {
            A_PLAY -> playing = !playing
            A_NEXT -> track = (track + 1) % tracks.size
            A_PREV -> track = (track + tracks.size - 1) % tracks.size
        }
        publish(c.applicationContext)
    }

    private fun publish(c: Context) {
        val s = session ?: return
        val (title, artist) = tracks[track]
        val art = art(track)
        s.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 214_000)
            .build())
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, 30_000, 1f)
            .build())
        val icon = Icon.createWithResource(c, R.drawable.ic_dot)
        nm(c).notify(ID_MEDIA, Notification.Builder(c, CH_MEDIA)
            .setSmallIcon(R.drawable.ic_dot)
            .setContentTitle(title)
            .setContentText(artist)
            .setLargeIcon(art)
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .addAction(Notification.Action.Builder(icon, "Précédent", pi(c, A_PREV)).build())
            .addAction(Notification.Action.Builder(icon, if (playing) "Pause" else "Lecture", pi(c, A_PLAY)).build())
            .addAction(Notification.Action.Builder(icon, "Suivant", pi(c, A_NEXT)).build())
            .setContentIntent(openApp(c))
            .setOngoing(playing)
            .build())
    }

    private fun art(i: Int): Bitmap = arts.getOrPut(i) {
        val colors = listOf(
            intArrayOf(0xFF1D16C8.toInt(), 0xFFD88CFF.toInt()),
            intArrayOf(0xFF03041A.toInt(), 0xFF4C5BFF.toInt()),
            intArrayOf(0xFF4C5BFF.toInt(), 0xFFFFB224.toInt()),
        )[i % 3]
        Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).also { b ->
            val p = Paint().apply { shader = LinearGradient(0f, 0f, 256f, 256f, colors[0], colors[1], Shader.TileMode.CLAMP) }
            Canvas(b).drawRect(0f, 0f, 256f, 256f, p)
        }
    }

    fun stopAll(c: Context) {
        nm(c).cancelAll()
        session?.release()
        session = null
        playing = false
    }
}

class TestActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (val a = i.action) {
            TestFeeds.A_ANSWER -> TestFeeds.ongoingCall(c)
            TestFeeds.A_DECLINE, TestFeeds.A_HANG_UP -> TestFeeds.endCall(c)
            TestFeeds.A_STOP_TIMER -> TestFeeds.stopTimer(c)
            TestFeeds.A_STOP_ALARM -> TestFeeds.stopAlarm(c)
            TestFeeds.A_REPLY -> {
                val txt = android.app.RemoteInput.getResultsFromIntent(i)?.getCharSequence("reply")
                android.util.Log.i("MiraiDot", "test : réponse reçue « $txt »")
                TestFeeds.clearMessage(c)
            }
            TestFeeds.A_PLAY, TestFeeds.A_NEXT, TestFeeds.A_PREV -> TestFeeds.control(c, a)
            // Démo et tests automatiques (adb) : non exporté, seul le système/root peut l'envoyer
            "com.mirai.dynamicdot.TEST_MUSIC" -> TestFeeds.startMusic(c)
            "com.mirai.dynamicdot.TEST_TIMER" -> TestFeeds.timer(c, 120)
            "com.mirai.dynamicdot.TEST_CALL" -> TestFeeds.incomingCall(c)
            "com.mirai.dynamicdot.TEST_MESSAGE" -> TestFeeds.notification(c)
            "com.mirai.dynamicdot.TEST_ALARM" -> TestFeeds.alarm(c)
            "com.mirai.dynamicdot.TEST_STOP" -> TestFeeds.stopAll(c)
        }
    }
}
