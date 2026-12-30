package tutor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConversationUiTest {
    @Test
    fun onlyExplicitConsentEnablesTheComposer() {
        val state = ConversationUiState(stage = ConversationStage.Consent, text = "Hello")
        assertFalse(state.showComposer)
        assertFalse(state.canRecord)
        assertFalse(state.canSendText)
        assertTrue(state.copy(stage = ConversationStage.Idle).canSendText)
    }

    @Test
    fun retryingConsentFetchDoesNotAcceptTerms() {
        val state = ConversationUiState(stage = ConversationStage.Consent, canAcceptConsent = false)
        assertEquals(null, state.copy(checkingConsent = true).consentAction)
        assertEquals(ConversationAction.Retry, state.consentAction)
        assertEquals(ConversationAction.AcceptConsent, state.copy(canAcceptConsent = true).consentAction)
        assertEquals(null, state.copy(stage = ConversationStage.Idle).consentAction)
    }

    @Test
    fun permissionFailureLeavesTextAvailableWithoutAnotherPrompt() {
        for (status in listOf(MicrophoneUiPermission.DENIED, MicrophoneUiPermission.RESTRICTED)) {
            val state = ConversationUiState(permission = status, text = "Can we talk?")
            assertFalse(state.canRecord)
            assertTrue(state.canSendText)
            assertTrue(state.showSettings)
        }
    }

    @Test
    fun recordAndSubmitAreMutuallyExclusive() {
        val state = ConversationUiState()
        assertTrue(state.canRecord)
        assertFalse(state.canSendText)
        assertFalse(state.copy(text = "   ").canSendText)
        assertFalse(state.copy(text = "Draft").canRecord)
        for (stage in listOf(
            ConversationStage.Recording, ConversationStage.VoiceDraft,
            ConversationStage.Sending, ConversationStage.Processing,
        )) {
            assertFalse(state.copy(stage = stage).canRecord)
            assertFalse(state.copy(stage = stage, text = "Draft").canSendText)
        }
    }

    @Test
    fun retryHasPriorityOverSubmittingAnotherTurn() {
        val state = ConversationUiState(
            stage = ConversationStage.Error,
            text = "Draft",
            canRetry = true,
        )
        assertFalse(state.showComposer)
        assertTrue(state.copy(canRetry = false).canSendText)
        assertTrue(state.copy(stage = ConversationStage.Completed).showComposer)
        assertFalse(state.copy(stage = ConversationStage.Completed, playing = true).canRecord)
    }

    @Test
    fun limitMatchesBackendUnicodeCodePoints() {
        val draft = ConversationUiState(text = "a".repeat(1999) + "🙂")
        assertTrue(draft.canSendText)
        assertFalse(draft.copy(text = draft.text + "x").canSendText)
    }

    @Test
    fun recordingClockNeverRoundsUp() {
        assertEquals("00:00", recordingClock(-1))
        assertEquals("00:59", recordingClock(59_999))
        assertEquals("01:00", recordingClock(60_000))
    }
}
