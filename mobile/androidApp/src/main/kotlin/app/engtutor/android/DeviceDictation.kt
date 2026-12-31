package app.engtutor.android

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Main-thread only. Never fall back to a network recognizer. */
internal class DeviceDictation(private val context: Context) {
    private var active: SpeechRecognizer? = null
    private var unavailable = false

    private var stoppedAt = 0L
    private var ended: CompletableDeferred<Unit>? = null

    fun finish() {
        if (active == null) return
        stoppedAt = android.os.SystemClock.elapsedRealtime()
        ended?.complete(Unit)
        active?.stopListening()
    }
    fun cancel() = active?.cancel()

    suspend fun listen(preview: (String) -> Unit, transcribing: () -> Unit): String? {
        if (unavailable || Build.VERSION.SDK_INT < 31) return null
        val engine = runCatching {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return null
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        }.getOrNull() ?: return null
        active = engine
        stoppedAt = 0L
        val result = CompletableDeferred<String?>()
        val end = CompletableDeferred<Unit>()
        ended = end
        result.invokeOnCompletion { end.complete(Unit) }
        var began = false

        fun best(data: Bundle?) = data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        try {
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() { began = true }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onEndOfSpeech() {
                    if (active !== engine || result.isCompleted) return
                    began = true
                    if (stoppedAt == 0L) stoppedAt = android.os.SystemClock.elapsedRealtime()
                    end.complete(Unit)
                    transcribing()
                }
                override fun onPartialResults(data: Bundle?) {
                    val text = best(data)
                    if (active === engine && !result.isCompleted && text.isNotEmpty()) {
                        began = true
                        preview(text)
                    }
                }
                override fun onResults(data: Bundle?) {
                    result.complete(best(data))
                }
                override fun onError(error: Int) {
                    if (active !== engine || result.isCompleted) return
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        result.completeExceptionally(tutor.domain.MicrophoneDenied())
                        return
                    }
                    val silence = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    if (!silence) unavailable = true
                    // Never start a second capture after the user has spoken.
                    result.complete(if (began || silence || stoppedAt != 0L) "" else null)
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            if (runCatching { engine.startListening(intent) }.isFailure) {
                unavailable = true
                return null
            }
            // Give the recognizer a chance to finalize a long utterance before releasing it.
            withTimeoutOrNull(30_000L) { end.await() }
            if (!result.isCompleted && stoppedAt == 0L) finish()
            val text = withTimeoutOrNull(4_000L) { result.await() }
            if (!result.isCompleted) return ""
            if (!text.isNullOrBlank() && stoppedAt != 0L) {
                android.util.Log.d("TutorLatency", "deviceFinalMs=${android.os.SystemClock.elapsedRealtime() - stoppedAt}")
            }
            return text
        } finally {
            ended = null
            active = null
            engine.destroy()
        }
    }
}
