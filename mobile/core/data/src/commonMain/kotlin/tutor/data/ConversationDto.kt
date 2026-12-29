package tutor.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tutor.model.AudioBlobId
import tutor.model.Correction
import tutor.model.LocalMediaRef
import tutor.model.Turn
import tutor.model.TurnInput
import tutor.model.TurnResult
import tutor.model.TurnStatus

internal val conversationJson = Json { ignoreUnknownKeys = true }

@Serializable
internal data class ConsentDto(
    @SerialName("policy_version") val version: String,
    val accepted: Boolean? = null,
    @SerialName("accepted_at") val acceptedAt: String? = null,
)

@Serializable
internal data class SessionDto(
    val id: String,
    @SerialName("client_session_id") val clientId: String,
    val status: String,
)

@Serializable
internal data class DestinationDto(
    val id: String,
    @SerialName("upload_url") val url: String,
    val method: String,
    val headers: Map<String, String>,
    @SerialName("max_bytes") val limit: Long,
)

@Serializable
internal data class ProblemDto(val code: String, val retryable: Boolean)

@Serializable
internal data class PlaybackDto(val state: String, val url: String? = null)

@Serializable
internal data class CorrectionDto(
    val original: String,
    val corrected: String,
    val explanation: String,
)

@Serializable
internal data class ResultDto(
    @SerialName("user_text") val userText: String,
    @SerialName("user_speech_seconds") val seconds: Double? = null,
    @SerialName("speech_duration_quality") val quality: String,
    @SerialName("reply_text") val reply: String,
    val corrections: List<CorrectionDto>,
    val audio: PlaybackDto,
) {
    fun toModel(): TurnResult {
        require(userText.isNotBlank() && reply.isNotBlank())
        require(seconds == null || seconds in 0.0..60.0)
        return TurnResult(
            userText, reply,
            corrections.map { Correction(it.original, it.corrected, it.explanation) },
            seconds?.let { (it * 1000).toLong() }, quality, audio.state == "ready",
        )
    }
}

@Serializable
internal data class RemoteTurn(
    val id: String,
    @SerialName("client_turn_id") val clientId: String,
    @SerialName("session_id") val session: String,
    val status: String,
    val phase: String? = null,
    val result: ResultDto? = null,
    val error: ProblemDto? = null,
) {
    fun checkedFor(draft: Intent, sessionId: String): RemoteTurn {
        require(clientId == draft.clientId && session == sessionId)
        require(id.matches(resourceId) && (draft.remote == null || id == draft.remote.id))
        require(status in setOf("queued", "processing", "completed", "failed", "cancelled"))
        require((status == "completed") == (result != null))
        require((status == "failed") == (error != null))
        result?.toModel()
        return this
    }

    fun withoutLink() = copy(result = result?.copy(audio = result.audio.copy(url = null)))
}

// IDs are interpolated as path segments only after validation.
internal val resourceId = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

@Serializable
internal data class VoiceRef(val id: String, val duration: Long, val size: Long)

@Serializable
internal data class Intent(
    val clientId: String,
    val text: String? = null,
    val voice: VoiceRef? = null,
    val requestTts: Boolean,
    val uploadKey: String? = null,
    val uploadedId: String? = null,
    // Persisted before POST. Once true, replay the identical body even if the draft was evicted.
    val submitting: Boolean = false,
    val cancelKey: String? = null,
    val remote: RemoteTurn? = null,
    val discarded: Boolean = false,
    val localFailure: String? = null,
) {
    val pending get() = !discarded && localFailure == null && remote?.status in listOf(null, "queued", "processing")

    fun model(): Turn {
        val status = when {
            localFailure != null -> TurnStatus.FAILED
            discarded -> TurnStatus.CANCELLED
            remote == null -> TurnStatus.PENDING
            else -> TurnStatus.valueOf(remote.status.uppercase())
        }
        val input = when {
            text != null -> TurnInput.Text(text)
            voice != null -> TurnInput.Voice(
                LocalMediaRef(AudioBlobId(voice.id), "audio/wav", voice.duration, voice.size)
            )
            else -> null
        }
        return Turn(
            clientId, remote?.id, input, status, remote?.phase, remote?.result?.toModel(),
            localFailure ?: remote?.error?.code, remote?.error?.retryable == true,
        )
    }
}

@Serializable
internal data class Journal(
    val localSession: String,
    val serverSession: String? = null,
    val turns: List<Intent> = emptyList(),
    val consentVersion: String? = null,
    val consentKey: String? = null,
) {
    fun replace(turn: Intent) = copy(turns = turns.map { if (it.clientId == turn.clientId) turn else it })
}
