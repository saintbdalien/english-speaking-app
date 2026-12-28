package tutor.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

/** Construct in Activity.onCreate before STARTED. Requests are always initiated by the host. */
class AndroidAudioHost(private val activity: ComponentActivity, hasConsent: () -> Boolean) : DefaultLifecycleObserver, AudioHost {
    private val scope = MainScope()
    private val permission = AndroidMicrophone(activity)
    private val cache = AndroidAudioFiles(activity.applicationContext)
    private val device = AndroidDevice(activity, cache) { session.interrupt() }

    override val session: AudioSession = AudioSession(device, cache, permission, {
        activity.lifecycle.currentState == Lifecycle.State.RESUMED && hasConsent()
    }, scope)

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onPause(owner: LifecycleOwner) = session.interrupt()

    override fun onDestroy(owner: LifecycleOwner) = close()

    override fun close() {
        activity.lifecycle.removeObserver(this)
        permission.close()
        session.close()
        scope.cancel()
    }
}

private class AndroidMicrophone(private val host: ComponentActivity) : MicrophonePermission {
    private var waiting: CancellableContinuation<PermissionStatus>? = null
    private var asked = false
    private val launcher = host.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        waiting?.resume(if (granted) PermissionStatus.GRANTED else PermissionStatus.DENIED)
        waiting = null
    }

    override suspend fun current(): PermissionStatus = when {
        host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
            PermissionStatus.GRANTED
        asked || host.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) ->
            PermissionStatus.DENIED
        else -> PermissionStatus.UNKNOWN
    }

    override suspend fun request(): PermissionStatus {
        if (current() == PermissionStatus.GRANTED) return PermissionStatus.GRANTED
        if (waiting != null || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return PermissionStatus.RESTRICTED
        }
        return suspendCancellableCoroutine { result ->
            waiting = result
            asked = true
            try {
                launcher.launch(Manifest.permission.RECORD_AUDIO)
            } catch (_: IllegalStateException) {
                waiting = null
                result.resume(PermissionStatus.RESTRICTED)
            }
        }
    }

    fun close() {
        waiting?.cancel()
        waiting = null
        launcher.unregister()
    }
}

private class AndroidAudioFiles(context: Context) : AudioFiles {
    private val directory = File(context.cacheDir, "voice-drafts")
    init {
        clear()
    }

    fun file(id: String) = File(directory, "$id.wav")

    override fun save(bytes: ByteArray): String {
        check(directory.isDirectory || directory.mkdirs())
        val id = UUID.randomUUID().toString()
        val target = file(id)
        try {
            target.writeBytes(bytes)
            return id
        } catch (failure: Exception) {
            target.delete()
            throw failure
        }
    }

    override fun exists(id: String) = file(id).isFile

    override fun read(id: String, maxBytes: Int): ByteArray {
        val source = file(id)
        val length = source.length()
        require(length in HEADER.toLong()..maxBytes.toLong())
        return ByteArray(length.toInt()).also { bytes ->
            java.io.DataInputStream(source.inputStream()).use {
                it.readFully(bytes)
                check(it.read() == -1)
            }
        }
    }

    override fun delete(id: String) {
        val target = file(id)
        check(!target.exists() || target.delete())
    }

    override fun clear() {
        directory.listFiles()?.forEach { it.delete() }
    }
}

@Suppress("DEPRECATION")
private class AndroidDevice(
    context: Context,
    private val cache: AndroidAudioFiles,
    interrupt: () -> Unit,
) : AudioDevice {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioManager.OnAudioFocusChangeListener { change ->
        if (change < 0) interrupt()
    }
    private var input: AudioRecord? = null
    private var output: MediaPlayer? = null
    private var buffer = ByteArray(0)
    private var written = 0

    private fun acquire() {
        check(audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    override fun capture(durationMs: Long) {
        acquire()
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, channel, encoding)
        check(minimum > 0)
        val source = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, channel, encoding,
            maxOf(minimum, BYTES_PER_MS * 250))
        input = source
        check(source.state == AudioRecord.STATE_INITIALIZED)
        buffer = ByteArray(durationMs.toInt() * BYTES_PER_MS)
        written = 0
        source.startRecording()
        check(source.recordingState == AudioRecord.RECORDSTATE_RECORDING)
    }

    // Drain every 50 ms without blocking the host. Never write past the user's limit.
    private fun drain() {
        val source = checkNotNull(input)
        check(source.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        if (Build.VERSION.SDK_INT >= 29) check(source.activeRecordingConfiguration?.isClientSilenced != true)
        while (written < buffer.size) {
            val count = source.read(buffer, written, buffer.size - written, AudioRecord.READ_NON_BLOCKING)
            check(count >= 0)
            if (count == 0) break
            written += count
        }
    }

    override fun isRecording(): Boolean {
        drain()
        return written < buffer.size
    }

    override fun finish(): ByteArray {
        drain()
        return wav(buffer.copyOf(written))
    }

    override fun releaseCapture() {
        input?.let {
            runCatching { it.stop() }
            it.release()
        }
        input = null
        buffer.fill(0)
        buffer = ByteArray(0)
        audio.abandonAudioFocus(focus)
    }

    override fun play(id: String) {
        acquire()
        val target = output ?: MediaPlayer().also { player ->
            output = player
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            player.setDataSource(cache.file(id).absolutePath)
            player.prepare()
        }
        target.start()
    }

    override fun isPlaying() = output?.isPlaying == true
    override fun pause() { output?.pause() }
    override fun releasePlayback() {
        output?.release()
        output = null
        audio.abandonAudioFocus(focus)
    }

    override fun close() = Unit
}
