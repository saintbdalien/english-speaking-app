package app.engtutor.android

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import tutor.domain.PersonalSpeech
import java.util.Locale
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Uses only the explicitly on-device recognizer and an offline TTS voice. */
internal class AndroidPersonalSpeech(private val activity: ComponentActivity) : PersonalSpeech {
    private var permissionWaiter: Continuation<Boolean>? = null
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionWaiter?.resume(granted)
        permissionWaiter = null
    }
    private val ttsReady = CompletableDeferred<Boolean>()
    private val tts = TextToSpeech(activity) { ttsReady.complete(it == TextToSpeech.SUCCESS) }
    private var recognizer: SpeechRecognizer? = null
    private var recognitionWaiter: CancellableContinuation<String>? = null

    override suspend fun recognizeEnglish(): String {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val granted = suspendCancellableCoroutine { continuation ->
                permissionWaiter = continuation
                permission.launch(Manifest.permission.RECORD_AUDIO)
                continuation.invokeOnCancellation { permissionWaiter = null }
            }
            if (!granted) throw IllegalStateException("Microphone permission denied")
        }
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)) {
            throw IllegalStateException("On-device speech recognition unavailable")
        }
        return suspendCancellableCoroutine { continuation ->
            val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(activity)
            recognizer = engine
            recognitionWaiter = continuation
            fun finish(text: String?, error: String?) {
                if (!continuation.isActive) return
                recognizer = null
                recognitionWaiter = null
                engine.destroy()
                if (text.isNullOrBlank()) continuation.resumeWithException(IllegalStateException(error ?: "No speech recognized"))
                else continuation.resume(text)
            }
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) = finish(null, "Speech recognition failed ($error)")
                override fun onResults(results: Bundle?) = finish(
                    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull(), null,
                )
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            continuation.invokeOnCancellation {
                activity.runOnUiThread {
                    if (recognizer === engine) recognizer = null
                    if (recognitionWaiter === continuation) recognitionWaiter = null
                    engine.destroy()
                }
            }
            engine.startListening(intent)
        }
    }

    override suspend fun speakEnglish(text: String): Boolean {
        if (!ttsReady.await()) return false
        val voice = tts.voices?.firstOrNull {
            it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired
        } ?: return false
        if (tts.setVoice(voice) != TextToSpeech.SUCCESS) return false
        return tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "personal-answer") == TextToSpeech.SUCCESS
    }

    override fun stop() {
        recognitionWaiter?.cancel()
        recognitionWaiter = null
        recognizer?.destroy()
        recognizer = null
        tts.stop()
    }

    fun close() {
        stop()
        permission.unregister()
        tts.shutdown()
    }
}
