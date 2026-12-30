package tutor.model

data class SpeechConsent(val policyVersion: String, val accepted: Boolean)

sealed interface TurnInput {
    data class Text(val text: String) : TurnInput
    data class Voice(val media: LocalMediaRef) : TurnInput
}

enum class TurnStatus { PENDING, QUEUED, PROCESSING, COMPLETED, FAILED, CANCELLED }

data class Correction(val original: String, val corrected: String, val explanation: String)

data class TurnResult(
    val transcript: String,
    val replyText: String,
    val corrections: List<Correction>,
    val durationMs: Long?,
    val durationQuality: String,
    val audioAvailable: Boolean,
)

data class Turn(
    val clientTurnId: String,
    val serverId: String?,
    val input: TurnInput?,
    val status: TurnStatus,
    val phase: String? = null,
    val result: TurnResult? = null,
    val failureCode: String? = null,
    val retryable: Boolean = false,
)
