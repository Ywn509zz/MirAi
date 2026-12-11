package com.mirai.soma

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * Le modèle de langage de Sōma, sur le téléphone (llama.cpp, aucun réseau).
 * Pour l'instant : soma-mini (Qwen2.5 0,5 B, 4 bits, ~400 Mo), placé dans
 * Android/data/com.mirai.soma/files/soma-mini.gguf.
 */
object Llm {
    private const val TAG = "Soma"
    const val MODEL_FILE = "soma-mini.gguf"

    private val SYSTEM = """
        Tu es Sōma, l'assistant de MirAi, sur le téléphone de l'utilisateur. Tu tournes entièrement sur le téléphone, sans internet.
        Réponds toujours en français, simplement et brièvement (deux à quatre phrases), sans liste ni code sauf si on te le demande.
        MirAi comprend : le Dynamic Dot (le point autour de la caméra qui montre musique, appels, minuteurs, notifications),
        le Liquid Drop (volets en verre flouté), le Mode Station (le téléphone affiché en fenêtres sur un Mac ou un PC, en local).
    """.trimIndent()

    private external fun init(nativeLibDir: String)
    private external fun load(modelPath: String): Int
    private external fun prepare(): Int
    private external fun processSystemPrompt(systemPrompt: String): Int
    private external fun processUserPrompt(userPrompt: String, predictLength: Int): Int
    private external fun generateNextToken(): String?
    private external fun unload()

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "SomaLlm") }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var ready = false
    @Volatile private var failed = false
    private var conversationId: String? = null

    fun modelFile(c: Context): File = File(c.getExternalFilesDir(null), MODEL_FILE)

    private fun ensureLoaded(c: Context): Boolean {
        if (ready) return true
        if (failed) return false
        val f = modelFile(c)
        if (f.length() < 1_000_000) return false
        return try {
            val t0 = SystemClock.uptimeMillis()
            System.loadLibrary("soma_llm")
            init(c.applicationInfo.nativeLibraryDir)
            if (load(f.absolutePath) != 0) { failed = true; Log.e(TAG, "modèle illisible"); return false }
            // modèle chargé mais contexte impossible : on le libère au lieu de le garder pour rien
            if (prepare() != 0) { unload(); failed = true; Log.e(TAG, "modèle illisible"); return false }
            ready = true
            Log.i(TAG, "modèle chargé en ${SystemClock.uptimeMillis() - t0} ms")
            true
        } catch (t: Throwable) {
            failed = true
            Log.e(TAG, "modèle indisponible", t)
            false
        }
    }

    /** Charge le modèle en avance (appui long sur le bouton latéral), pour répondre plus vite. */
    fun warmUp(c: Context) = worker.execute { ensureLoaded(c.applicationContext) }

    /**
     * Répond à [question] dans [conv] : [onPartial] reçoit le texte au fil de l'écriture (fil principal),
     * [onDone] la réponse complète. Sans modèle, Sōma garde ses réponses de base.
     */
    fun ask(c: Context, conv: Conversation, question: String, onPartial: (String) -> Unit, onDone: (String) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            // D'abord les actions sur le téléphone (Bluetooth, lampe, minuteur…), sans passer par le modèle
            Actions.handle(app, question)?.let { r -> Log.i(TAG, "action : $r"); main.post { onDone(r) }; return@execute }
            if (!ensureLoaded(app)) {
                val r = Brain.reply(question)
                main.post { onDone(r) }
                return@execute
            }
            try {
                if (conversationId != conv.id) {
                    if (processSystemPrompt(SYSTEM) != 0) {
                        // le cache a été vidé : il faudra tout refaire au prochain message
                        conversationId = null
                        main.post { onDone(Brain.reply(question)) }
                        return@execute
                    }
                    conversationId = conv.id
                }
                val t0 = SystemClock.uptimeMillis()
                if (processUserPrompt(question, 320) != 0) { main.post { onDone(Brain.reply(question)) }; return@execute }
                val sb = StringBuilder()
                var lastSent = 0L
                var n = 0
                while (true) {
                    val piece = generateNextToken() ?: break
                    sb.append(piece); n++
                    val now = SystemClock.uptimeMillis()
                    if (now - lastSent > 90) {
                        lastSent = now
                        val s = sb.toString().trim()
                        main.post { onPartial(s) }
                    }
                }
                val dt = (SystemClock.uptimeMillis() - t0).coerceAtLeast(1)
                Log.i(TAG, "réponse : $n jetons en $dt ms (${n * 1000 / dt} jetons/s)")
                val r = sb.toString().trim().ifEmpty { "Je n'ai pas de réponse à ça." }
                main.post { onDone(r) }
            } catch (t: Throwable) {
                Log.e(TAG, "génération impossible", t)
                main.post { onDone(Brain.reply(question)) }
            }
        }
    }
}
