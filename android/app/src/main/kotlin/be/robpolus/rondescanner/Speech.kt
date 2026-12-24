package be.robpolus.rondescanner

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** Luistert door tot stop(). Geeft de straatnamen als hint mee aan de spraakherkenning (Android 13+). */
class Speech(
    private val ctx: Context,
    private val hints: List<String>,
    private val onHeard: (List<String>) -> Unit,
    private val onMessage: (String) -> Unit,
    private val onStopped: () -> Unit,
) : RecognitionListener {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null
    var active = false
        private set

    private val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "nl-BE")
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        if (Build.VERSION.SDK_INT >= 33) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(hints))
    }

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            onMessage("Geen spraakherkenning op dit toestel")
            onStopped()
            return
        }
        active = true
        headset(true)
        rec = SpeechRecognizer.createSpeechRecognizer(ctx).also { it.setRecognitionListener(this) }
        listen()
    }

    fun stop() {
        if (!active) return
        active = false
        main.removeCallbacksAndMessages(null)
        rec?.destroy()
        rec = null
        headset(false)
        onStopped()
    }

    private fun listen() { if (active) rec?.startListening(intent) }
    private fun again(delay: Long) { main.removeCallbacksAndMessages(null); main.postDelayed(::listen, delay) }

    /** Vraagt Android om de microfoon van een bluetooth-oortje te gebruiken; bedrade oortjes kiest het zelf. */
    private fun headset(on: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        if (!on) return audio.clearCommunicationDevice()
        audio.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }?.let { audio.setCommunicationDevice(it) }
    }

    override fun onReadyForSpeech(params: Bundle?) = onMessage("Luisteren…")
    override fun onResults(results: Bundle?) {
        val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        if (active && heard.isNotEmpty()) onHeard(heard)
        again(50)
    }
    override fun onError(error: Int) {
        if (!active) return
        when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> again(50)
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> again(500)
            else -> {
                onMessage(when (error) {
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Geen internet voor spraak"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microfoon niet toegestaan"
                    else -> "Spraakfout $error"
                })
                stop()
            }
        }
    }
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onPartialResults(partialResults: Bundle?) {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
