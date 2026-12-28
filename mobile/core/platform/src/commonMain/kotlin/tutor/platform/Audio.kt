package tutor.platform

import kotlinx.coroutines.flow.StateFlow
import tutor.model.AudioBlobId
import tutor.model.LocalMediaRef

enum class PermissionStatus { UNKNOWN, GRANTED, DENIED, RESTRICTED }
enum class RecorderState { IDLE, RECORDING, INTERRUPTED, ERROR }
enum class PlayerState { IDLE, PLAYING, PAUSED, ERROR }

sealed interface AudioFailure {
    data object PermissionDenied : AudioFailure
    data object LimitReached : AudioFailure
    data object DeviceUnavailable : AudioFailure
    data object FileUnavailable : AudioFailure
}
sealed interface AudioOutcome<out T> {
    data class Ok<T>(val value: T) : AudioOutcome<T>
    data class Err(val reason: AudioFailure) : AudioOutcome<Nothing>
}
interface MicrophonePermission {
    suspend fun current(): PermissionStatus
    suspend fun request(): PermissionStatus
}
interface AudioRecorder {
    val state: StateFlow<RecorderState>
    suspend fun start(maxDurationMs: Long): AudioOutcome<Unit>
    suspend fun stop(): AudioOutcome<LocalMediaRef>
    suspend fun cancel()
    fun close()
}
interface AudioPlayer {
    val state: StateFlow<PlayerState>
    suspend fun play(media: LocalMediaRef): AudioOutcome<Unit>
    fun pause()
    fun stop()
    fun close()
}

interface LocalAudioStore {
    suspend fun exists(id: AudioBlobId): Boolean
    // Bounded first-release reader; reject oversized files before allocation.
    suspend fun readBounded(id: AudioBlobId, maxBytes: Int): ByteArray
    suspend fun remove(id: AudioBlobId)
    suspend fun clearExpired()
}
