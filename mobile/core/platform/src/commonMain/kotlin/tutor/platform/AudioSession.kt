package tutor.platform

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import tutor.model.AudioBlobId
import tutor.model.LocalMediaRef
import kotlin.time.TimeSource

interface AudioHost {
    val session: AudioSession
    fun close()
}

internal interface AudioDevice {
    fun capture(durationMs: Long)
    fun finish(): ByteArray
    fun releaseCapture()
    fun isRecording(): Boolean
    fun play(id: String)
    fun isPlaying(): Boolean
    fun pause()
    fun releasePlayback()
    fun close()
}

internal interface AudioFiles {
    fun save(bytes: ByteArray): String
    fun exists(id: String): Boolean
    fun read(id: String, maxBytes: Int): ByteArray
    fun delete(id: String)
    fun clear()
}

/** One foreground host, confined to its main dispatcher. No automatic permission prompts. */
class AudioSession internal constructor(
    private val device: AudioDevice,
    private val files: AudioFiles,
    val microphone: MicrophonePermission,
    private val hasConsent: () -> Boolean,
    private val scope: CoroutineScope,
    private val elapsedMs: () -> Long = TimeSource.Monotonic.markNow().let { start ->
        { start.elapsedNow().inWholeMilliseconds }
    },
) {
    private companion object {
        const val RETENTION_MS = 86_400_000L
    }

    private val recorded = MutableStateFlow(RecorderState.IDLE)
    private val played = MutableStateFlow(PlayerState.IDLE)
    private data class Draft(val media: LocalMediaRef, val expiry: Job, val createdAt: Long)
    private val drafts = mutableMapOf<AudioBlobId, Draft>()
    private var playing: AudioBlobId? = null
    private var duration = 0L
    private var pending: LocalMediaRef? = null
    private var watch: Job? = null
    private var closed = false

    val store: LocalAudioStore = object : LocalAudioStore {
        override suspend fun exists(id: AudioBlobId): Boolean {
            clearExpired()
            if (id !in drafts) return false
            if (files.exists(id.value)) return true
            remove(id)
            return false
        }

        override suspend fun readBounded(id: AudioBlobId, maxBytes: Int): ByteArray {
            check(exists(id))
            require(maxBytes > 0)
            return files.read(id.value, minOf(MAX_BYTES, maxBytes))
        }

        override suspend fun remove(id: AudioBlobId) {
            if (id !in drafts) return
            if (id == playing) player.stop()
            if (id == pending?.id) pending = null
            files.delete(id.value)
            drafts.remove(id)?.expiry?.cancel()
        }

        override suspend fun clearExpired() {
            for ((id, draft) in drafts.toMap()) {
                if (elapsedMs() - draft.createdAt >= RETENTION_MS) remove(id)
            }
        }
    }

    /** Call on confirmed turn acceptance. Keep the same bytes across ambiguous retries. */
    suspend fun uploadAccepted(id: AudioBlobId) = store.remove(id)

    /** Ephemeral server reply; removed with this foreground audio host. */
    suspend fun importPlaybackWav(bytes: ByteArray): AudioOutcome<LocalMediaRef> {
        currentCoroutineContext().ensureActive()
        if (closed || !scope.isActive) return AudioOutcome.Err(AudioFailure.DeviceUnavailable)
        return try {
            val durationMs = playbackDurationMs(bytes)
            val id = AudioBlobId(files.save(bytes))
            val media = LocalMediaRef(id, MIME, durationMs, bytes.size.toLong())
            val expiry = scope.launch {
                delay(RETENTION_MS)
                store.remove(id)
            }
            drafts[id] = Draft(media, expiry, elapsedMs())
            AudioOutcome.Ok(media)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            AudioOutcome.Err(AudioFailure.FileUnavailable)
        }
    }

    val recorder: AudioRecorder = object : AudioRecorder {
        override val state = recorded.asStateFlow()

        override suspend fun start(maxDurationMs: Long): AudioOutcome<Unit> {
            currentCoroutineContext().ensureActive()
            if (maxDurationMs !in 1..MAX_MS) return AudioOutcome.Err(AudioFailure.LimitReached)
            if (!hasConsent() || microphone.current() != PermissionStatus.GRANTED) {
                return AudioOutcome.Err(AudioFailure.PermissionDenied)
            }
            if (closed || duration != 0L || pending != null || playing != null || !scope.isActive) {
                return AudioOutcome.Err(AudioFailure.DeviceUnavailable)
            }
            try {
                device.capture(maxDurationMs)
                duration = maxDurationMs
                recorded.value = RecorderState.RECORDING
                watch = scope.launch {
                    var remaining = maxDurationMs
                    while (remaining > 0) {
                        val step = minOf(remaining, 50L)
                        delay(step)
                        remaining -= step
                        if (!hasConsent() || microphone.current() != PermissionStatus.GRANTED) {
                            interrupt()
                            return@launch
                        }
                        val capturing = try {
                            device.isRecording()
                        } catch (_: Exception) {
                            interrupt()
                            return@launch
                        }
                        if (!capturing) break
                    }
                    finishDraft(automatic = true)
                }
                return AudioOutcome.Ok(Unit)
            } catch (failure: Exception) {
                duration = 0
                device.releaseCapture()
                if (failure is CancellationException) throw failure
                recorded.value = RecorderState.ERROR
                return AudioOutcome.Err(AudioFailure.DeviceUnavailable)
            }
        }

        override suspend fun stop(): AudioOutcome<LocalMediaRef> {
            currentCoroutineContext().ensureActive()
            pending?.let {
                if (!hasConsent()) {
                    cancel()
                    return AudioOutcome.Err(AudioFailure.PermissionDenied)
                }
                pending = null
                return AudioOutcome.Ok(it)
            }
            if (duration == 0L) return AudioOutcome.Err(AudioFailure.DeviceUnavailable)
            if (!hasConsent() || microphone.current() != PermissionStatus.GRANTED) {
                interrupt()
                return AudioOutcome.Err(AudioFailure.PermissionDenied)
            }
            return finishDraft()
        }

        override suspend fun cancel() {
            discard()
            recorded.value = RecorderState.IDLE
        }

        override fun close() = this@AudioSession.close()
    }

    private fun finishDraft(automatic: Boolean = false): AudioOutcome<LocalMediaRef> {
        watch?.cancel()
        val limit = duration
        duration = 0
        try {
            val bytes = device.finish()
            if (bytes.size > HEADER + limit * BYTES_PER_MS) {
                recorded.value = RecorderState.ERROR
                return AudioOutcome.Err(AudioFailure.LimitReached)
            }
            val pcm = pcmFromWav(bytes)
            require(pcm.any { it != 0.toByte() })
            require(bytes.size == HEADER + pcm.size)
            val id = AudioBlobId(files.save(bytes))
            val media = LocalMediaRef(id, MIME, pcm.size.toLong() / BYTES_PER_MS, bytes.size.toLong())
            val expiry = scope.launch {
                delay(RETENTION_MS)
                store.remove(id)
            }
            drafts[id] = Draft(media, expiry, elapsedMs())
            if (automatic) pending = media
            recorded.value = RecorderState.IDLE
            return AudioOutcome.Ok(media)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            recorded.value = RecorderState.ERROR
            return AudioOutcome.Err(AudioFailure.FileUnavailable)
        } finally {
            device.releaseCapture()
        }
    }

    val player: AudioPlayer = object : AudioPlayer {
        override val state = played.asStateFlow()

        override suspend fun play(media: LocalMediaRef): AudioOutcome<Unit> {
            currentCoroutineContext().ensureActive()
            if (closed || duration != 0L) return AudioOutcome.Err(AudioFailure.DeviceUnavailable)
            if (!store.exists(media.id) || drafts[media.id]?.media != media) return AudioOutcome.Err(AudioFailure.FileUnavailable)
            if (playing != media.id) stop()
            try {
                device.play(media.id.value)
                playing = media.id
                played.value = PlayerState.PLAYING
                watch?.cancel()
                watch = scope.launch {
                    while (true) {
                        delay(100)
                        if (!runCatching { device.isPlaying() }.getOrDefault(false)) {
                            stop()
                            break
                        }
                    }
                }
                return AudioOutcome.Ok(Unit)
            } catch (failure: Exception) {
                if (playing == null) device.releasePlayback() else stop()
                if (failure is CancellationException) throw failure
                played.value = PlayerState.ERROR
                return AudioOutcome.Err(AudioFailure.DeviceUnavailable)
            }
        }

        override fun pause() {
            if (played.value == PlayerState.PLAYING) {
                watch?.cancel()
                runCatching { device.pause() }.onSuccess { played.value = PlayerState.PAUSED }
                    .onFailure { stop() }
            }
        }

        override fun stop() {
            if (playing != null) {
                watch?.cancel()
                device.releasePlayback()
                playing = null
            }
            played.value = PlayerState.IDLE
        }

        override fun close() = this@AudioSession.close()
    }

    private fun discard() {
        if (duration != 0L) {
            watch?.cancel()
            duration = 0
            device.releaseCapture()
        }
        pending?.let { clip ->
            runCatching { files.delete(clip.id.value) }.onSuccess {
                drafts.remove(clip.id)?.expiry?.cancel()
            }
            pending = null
        }
    }

    fun interrupt() {
        player.stop()
        if (duration != 0L || pending != null) {
            discard()
            recorded.value = RecorderState.INTERRUPTED
        }
    }

    fun close() {
        if (closed) return
        closed = true
        player.stop()
        discard()
        recorded.value = RecorderState.IDLE
        device.close()
        drafts.values.forEach { it.expiry.cancel() }
        drafts.clear()
        files.clear()
    }
}
