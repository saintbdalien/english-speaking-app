package tutor.domain

import kotlinx.coroutines.flow.Flow
import tutor.model.SpeechConsent
import tutor.model.Turn
import tutor.model.TurnInput

interface ConversationRepository {
    /** Server policy for the explicit consent action. Recheck on foreground or 403. */
    suspend fun currentConsent(): Outcome<SpeechConsent>
    suspend fun acceptConsent(policyVersion: String): Outcome<SpeechConsent>

    /** Ordered local snapshots. Only PENDING is local. The remaining statuses are server states. */
    fun observeTurns(): Flow<List<Turn>>

    /** Persist before HTTP. Only one non-terminal turn may be submitted at once. */
    suspend fun enqueueTurn(input: TurnInput, requestTts: Boolean = true): Outcome<Turn>

    /** Resume upload/submission or poll once. The foreground owner schedules the next attempt. */
    suspend fun syncPending(): Outcome<Unit>

    /** Use clientTurnId. A confirmed terminal retry creates a new intent only on explicit action. */
    suspend fun retryPending(id: String): Outcome<Unit>
    suspend fun cancel(id: String): Outcome<Unit>

    /** Fetch a fresh signed destination from the turn on each playback. */
    suspend fun replyAudio(id: String): Outcome<ByteArray>
}

private fun String.validText(): Boolean {
    if (isBlank() || length > 4000 || '\u0000' in this) return false
    var i = 0
    var count = 0
    while (i < length) {
        val char = this[i++]
        if (char.isLowSurrogate()) return false
        if (char.isHighSurrogate() && (i >= length || !this[i++].isLowSurrogate())) return false
        if (++count > 2000) return false
    }
    return true
}

fun TurnInput.valid(): Boolean = when (this) {
    is TurnInput.Text -> text.validText()
    is TurnInput.Voice -> media.mimeType == "audio/wav" && media.id.value.isNotBlank() &&
        media.sizeBytes in 76L..1_920_044L && media.durationMs in 1L..60_000L &&
        (media.sizeBytes - 44L) % 2L == 0L && (media.sizeBytes - 44L) / 32L == media.durationMs
}

class SubmitTurnUseCase(private val repository: ConversationRepository) {
    suspend operator fun invoke(input: TurnInput, requestTts: Boolean = true): Outcome<Turn> {
        val normalized = if (input is TurnInput.Text) TurnInput.Text(input.text.trim()) else input
        if (!normalized.valid()) return Outcome.Err(AppError.Permanent("VALIDATION_ERROR"))
        return repository.enqueueTurn(normalized, requestTts)
    }
}
