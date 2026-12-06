package com.mirai.soma

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** Exigée par Android pour un assistant. La voix n'est pas encore branchée : on répond « indisponible ». */
class SomaRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
    }
    override fun onCancel(listener: Callback) {}
    override fun onStopListening(listener: Callback) {}
}
