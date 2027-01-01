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
import androidx.lifecycle.Lifecycle
import dev.ffmpegkit.whisper.Whisper
import dev.ffmpegkit.whisper.WhisperConfig
import dev.ffmpegkit.whisper.WhisperModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tutor.domain.PersonalSpeech
import tutor.domain.SpeechPause
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var recording = false
    @Volatile private var stopRequested = false

    private val capture = Mutex()
    private val dictation = DeviceDictation(activity)
    private var whisper: WhisperModel? = null
    private var closed = false

    override suspend fun recognizeEnglish(autoFinish: Boolean, mixedLanguage: Boolean, onPreview: (String) -> Unit, onTranscribing: () -> Unit): String = capture.withLock {
        check(!closed)
        try {
            recognize(autoFinish, mixedLanguage, onPreview, onTranscribing)
        } catch (_: SecurityException) {
            throw tutor.domain.MicrophoneDenied()
        } finally {
            if (closed) releaseWhisper()
        }
    }

    private suspend fun recognize(autoFinish: Boolean, mixedLanguage: Boolean, onPreview: (String) -> Unit, onTranscribing: () -> Unit): String {
        stopRequested = false
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val granted = suspendCancellableCoroutine { continuation ->
                permissionWaiter = continuation
                permission.launch(Manifest.permission.RECORD_AUDIO)
                continuation.invokeOnCancellation { permissionWaiter = null }
            }
            if (!granted) throw tutor.domain.MicrophoneDenied()
        }
        check(!stopRequested) { "Recording stopped" }
        check(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val native = if (mixedLanguage) null else dictation.listen(onPreview, onTranscribing)
        coroutineContext.ensureActive()
        if (native != null) return native.also { check(it.isNotBlank()) { "No speech recognized" } }
        check(!stopRequested && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val loaded = whisper ?: run {
            val path = models.ensureWhisper().absolutePath
            withContext(NonCancellable) {
                Whisper.loadModel(activity, path).also { whisper = it }
            }
        }
        coroutineContext.ensureActive()
        check(!stopRequested && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val pcm = withContext(Dispatchers.IO) { recordPcm(autoFinish) }
        val started = android.os.SystemClock.elapsedRealtime()
        onTranscribing()
        return withContext(Dispatchers.Default) {
            val wav = File.createTempFile("utterance-", ".wav", activity.cacheDir)
            try {
                writeWav(wav, pcm)
                Whisper.transcribe(loaded, wav.absolutePath, WhisperConfig(language = "auto")).text.trim()
                    .also { check(it.isNotBlank()) { "No speech recognized" } }
            } finally {
                wav.delete()
                android.util.Log.d("TutorLatency", "whisperMs=${android.os.SystemClock.elapsedRealtime() - started}")
            }
        }
    }

    private suspend fun recordPcm(autoFinish: Boolean): ByteArray {
        val pause = SpeechPause()
        val rate = 16_000
        val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Microphone is unavailable" }
        val buffer = ByteArray(maxOf(minimum, 3200))
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw tutor.domain.MicrophoneDenied()
        }
        val audio = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buffer.size,
        )
        val pcm = ByteArrayOutputStream()
        try {
            check(audio.state == AudioRecord.STATE_INITIALIZED) { "Microphone is unavailable" }
            coroutineContext.ensureActive()
            check(!stopRequested)
            recorder = audio
            audio.startRecording()
            recording = !stopRequested
            // Match the system recognizer limit and stop early on silence.
            while (recording && pcm.size() < rate * 2 * 30) {
                coroutineContext.ensureActive()
                val count = audio.read(buffer, 0, buffer.size)
                if (!recording) break
                check(count > 0) { "Microphone read failed ($count)" }
                pcm.write(buffer, 0, count)
                if (count >= 2) {
                    var sum = 0L
                    for (i in 0 until count - 1 step 2) {
                        sum += kotlin.math.abs((buffer[i].toInt() and 255) or (buffer[i + 1].toInt() shl 8))
                    }
                    if (!pause.hasSpeech && pcm.size() > rate * 2 * 10) break
                    if (pause.update((sum / (count / 2)).toInt(), count * 500 / rate) && autoFinish) break
                }
            }
        } finally {
            recording = false
            recorder = null
            try {
                if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
            } finally { audio.release() }
        }
        check(pcm.size() > rate * 2 / 4) { "No speech recorded" }
        check(pause.hasSpeech) { "No speech detected" }
        return pcm.toByteArray()
    }

    private fun writeWav(output: File, pcm: ByteArray) {
        val rate = 16_000
        output.outputStream().use { out ->
            val length = pcm.size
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
            out.write(pcm)
        }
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
        val requested = android.os.SystemClock.elapsedRealtime()
        val id = UUID.randomUUID().toString()
        return suspendCancellableCoroutine { continuation ->
            val finished = AtomicBoolean(false)
            fun complete(utteranceId: String?, success: Boolean) {
                if (utteranceId != id) return
                if (finished.compareAndSet(false, true) && continuation.isActive) continuation.resume(success)
            }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (id == utteranceId) android.util.Log.d("TutorLatency",
                        "ttsStartMs=${android.os.SystemClock.elapsedRealtime() - requested}")
                }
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
        dictation.finish()
        stopCapture()
    }

    private fun stopCapture() {
        stopRequested = true
        recording = false
        recorder?.let { audio ->
            runCatching { if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop() }
        }
    }

    override fun stop() {
        dictation.cancel()
        stopCapture()
        tts.stop()
    }

    private fun releaseWhisper() {
        whisper?.let(Whisper::releaseModel)
        whisper = null
    }

    fun close() {
        closed = true
        if (!capture.isLocked) releaseWhisper()
        stop()
        permission.unregister()
        tts.shutdown()
    }
}
