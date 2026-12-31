package app.engtutor.android

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import dev.ffmpegkit.whisper.Whisper
import dev.ffmpegkit.whisper.WhisperConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tutor.domain.PersonalSpeech
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.Continuation
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/** Local microphone capture, Whisper transcription and installed offline TTS voice. */
internal class AndroidPersonalSpeech(
    private val activity: ComponentActivity,
    private val models: OfflineModels,
) : PersonalSpeech {
    private var permissionWaiter: Continuation<Boolean>? = null
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionWaiter?.resume(granted)
        permissionWaiter = null
    }
    private val ttsReady = CompletableDeferred<Boolean>()
    private val tts = TextToSpeech(activity) { ttsReady.complete(it == TextToSpeech.SUCCESS) }
    private var recorder: AudioRecord? = null
    @Volatile private var recording = false
    @Volatile private var stopRequested = false

    override suspend fun recognizeEnglish(): String {
        stopRequested = false
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val granted = suspendCancellableCoroutine { continuation ->
                permissionWaiter = continuation
                permission.launch(Manifest.permission.RECORD_AUDIO)
                continuation.invokeOnCancellation { permissionWaiter = null }
            }
            if (!granted) error("Microphone permission denied")
        }
        check(!stopRequested) { "Recording stopped" }
        val path = models.ensureWhisper()
        check(!stopRequested) { "Recording stopped" }
        val wav = withContext(Dispatchers.IO) { recordWav() }
        return try {
            withContext(Dispatchers.Default) {
                val loaded = Whisper.loadModel(activity, path.absolutePath)
                try {
                    Whisper.transcribe(loaded, wav.absolutePath, WhisperConfig(language = "auto")).text.trim()
                        .also { check(it.isNotBlank()) { "No speech recognized" } }
                } finally { Whisper.releaseModel(loaded) }
            }
        } finally { wav.delete() }
    }

    private suspend fun recordWav(): File {
        val rate = 16_000
        val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Microphone is unavailable" }
        val buffer = ByteArray(maxOf(minimum, 3200))
        val audio = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buffer.size,
        )
        check(audio.state == AudioRecord.STATE_INITIALIZED) { "Microphone is unavailable" }
        recorder = audio
        val pcm = ByteArrayOutputStream()
        try {
            audio.startRecording()
            recording = !stopRequested
            // Tap again to finish; ten seconds is the safety limit for one utterance.
            while (recording && pcm.size() < rate * 2 * 10) {
                coroutineContext.ensureActive()
                val count = audio.read(buffer, 0, buffer.size)
                if (!recording) break
                check(count >= 0) { "Microphone read failed ($count)" }
                pcm.write(buffer, 0, count)
            }
        } finally {
            recording = false
            if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
            audio.release()
            recorder = null
        }
        check(pcm.size() > rate * 2 / 4) { "No speech recorded" }
        val output = File.createTempFile("utterance-", ".wav", activity.cacheDir)
        output.outputStream().use { out ->
            val length = pcm.size()
            fun integer(value: Int, bytes: Int) { repeat(bytes) { out.write(value ushr (8 * it) and 0xff) } }
            out.write("RIFF".toByteArray())
            integer(length + 36, 4)
            out.write("WAVEfmt ".toByteArray())
            integer(16, 4)
            integer(1, 2)
            integer(1, 2)
            integer(rate, 4)
            integer(rate * 2, 4)
            integer(2, 2)
            integer(16, 2)
            out.write("data".toByteArray())
            integer(length, 4)
            pcm.writeTo(out)
        }
        return output
    }

    override suspend fun speakEnglish(text: String): Boolean {
        if (withTimeoutOrNull(5000L) { ttsReady.await() } != true) return false
        val preferred = tts.voice?.name
        val voices = tts.voices.orEmpty().filter {
            it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
        }.sortedWith(compareBy({ it.name != preferred }, { it.locale != Locale.US }))
        return withTimeoutOrNull(90000L) {
            voices.any { voice -> tts.setVoice(voice) == TextToSpeech.SUCCESS && play(text) }
        } ?: false
    }

    private suspend fun play(text: String): Boolean {
        val id = UUID.randomUUID().toString()
        return suspendCancellableCoroutine { continuation ->
            val finished = AtomicBoolean(false)
            fun complete(utteranceId: String?, success: Boolean) {
                if (utteranceId != id) return
                if (finished.compareAndSet(false, true) && continuation.isActive) continuation.resume(success)
            }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = complete(utteranceId, true)
                @Deprecated("Android callback")
                override fun onError(utteranceId: String?) = complete(utteranceId, false)
                override fun onError(utteranceId: String?, errorCode: Int) = complete(utteranceId, false)
                override fun onStop(utteranceId: String?, interrupted: Boolean) = complete(utteranceId, false)
            })
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) complete(id, false)
            continuation.invokeOnCancellation { tts.stop() }
        }
    }

    override fun stopListening() {
        stopRequested = true
        recording = false
        recorder?.let { audio ->
            runCatching { if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop() }
        }
    }

    override fun stop() {
        stopListening()
        tts.stop()
    }

    fun close() {
        stop()
        permission.unregister()
        tts.shutdown()
    }
}
