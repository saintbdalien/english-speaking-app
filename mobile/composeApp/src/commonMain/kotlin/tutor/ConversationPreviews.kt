package tutor

import androidx.compose.runtime.Composable
import org.jetbrains.compose.ui.tooling.preview.Preview
import tutor.ui.TutorTheme

@Preview
@Composable
private fun VoicePreview() {
    TutorTheme(darkMode = true) {
        ConversationScreen(
            ConversationUiState(stage = ConversationStage.VoiceDraft, elapsedMs = 12_500, canPlay = true),
        ) {}
    }
}

@Preview
@Composable
private fun ReplyPreview() {
    TutorTheme(darkMode = false) {
        ConversationScreen(
            ConversationUiState(
                stage = ConversationStage.Completed,
                transcript = "Yesterday I see a rainbow.",
                reply = "What colors did you notice first?",
                corrections = listOf(
                    UiCorrection("I see", "I saw", "Use the past tense when talking about yesterday.")
                ),
                canPlay = true,
            ),
        ) {}
    }
}

@Preview
@Composable
private fun PermissionPreview() {
    TutorTheme {
        ConversationScreen(
            ConversationUiState(permission = MicrophoneUiPermission.DENIED),
        ) {}
    }
}
