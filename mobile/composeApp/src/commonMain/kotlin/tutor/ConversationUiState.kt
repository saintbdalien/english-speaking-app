package tutor

internal enum class MicrophoneUiPermission { UNKNOWN, READY, DENIED, RESTRICTED }
internal enum class ConversationStage { Consent, Idle, Recording, VoiceDraft, Sending, Processing, Completed, Error }

internal data class UiCorrection(
    val original: String,
    val corrected: String,
    val explanation: String,
)

/** One turn and the next draft. The route owns media, IDs and in-flight work. */
internal data class ConversationUiState(
    val stage: ConversationStage = ConversationStage.Idle,
    val text: String = "",
    val permission: MicrophoneUiPermission = MicrophoneUiPermission.UNKNOWN,
    val elapsedMs: Long = 0L,
    val transcript: String = "",
    val reply: String = "",
    val corrections: List<UiCorrection> = emptyList(),
    val canPlay: Boolean = false,
    val playing: Boolean = false,
    /** User-facing message only, never raw exception text. */
    val error: String? = null,
    val canRetry: Boolean = false,
    val checkingConsent: Boolean = false,
    val canAcceptConsent: Boolean = true,
) {
    val consentAction: ConversationAction? get() = when {
        stage != ConversationStage.Consent || checkingConsent -> null
        canAcceptConsent -> ConversationAction.AcceptConsent
        else -> ConversationAction.Retry
    }

    val showComposer: Boolean get() = when (stage) {
        ConversationStage.Idle, ConversationStage.Completed -> true
        ConversationStage.Error -> !canRetry
        else -> false
    }

    val showSettings: Boolean get() = showComposer &&
        (permission == MicrophoneUiPermission.DENIED || permission == MicrophoneUiPermission.RESTRICTED)

    val canRecord: Boolean get() = showComposer && !showSettings && text.isBlank() && !playing

    // The v1 text limit counts Unicode code points, not UTF-16 code units.
    val tooLong: Boolean get() = text.count { !it.isLowSurrogate() } > 2_000
    val canSendText: Boolean get() = showComposer && text.isNotBlank() && !tooLong && !playing
}

internal sealed interface ConversationAction {
    data class TextChanged(val value: String) : ConversationAction
    data object AcceptConsent : ConversationAction
    data object StartRecording : ConversationAction
    data object StopRecording : ConversationAction
    data object Cancel : ConversationAction
    data object SendText : ConversationAction
    data object SendVoice : ConversationAction
    data object TogglePlayback : ConversationAction
    data object Retry : ConversationAction
    data object OpenSettings : ConversationAction
    data object Back : ConversationAction
}

internal fun recordingClock(elapsedMs: Long): String {
    val seconds = elapsedMs.coerceAtLeast(0) / 1000
    return (seconds / 60).toString().padStart(2, '0') + ":" + (seconds % 60).toString().padStart(2, '0')
}
