package tutor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tutor.strings.*
import tutor.ui.PageHeading
import tutor.ui.PrimaryAction
import tutor.ui.Space
import tutor.ui.SupportingText

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ConversationScreen(
    state: ConversationUiState,
    onAction: (ConversationAction) -> Unit,
) {
    val back = { onAction(ConversationAction.Back) }
    BackHandler(onBack = back)
    val title = stringResource(if (state.stage == ConversationStage.Consent) Res.string.chat_consent_title else Res.string.chat_title)
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 540.dp).fillMaxSize().semantics { paneTitle = title }
                    .verticalScroll(rememberScrollState()).padding(horizontal = Space.large, vertical = Space.medium),
                verticalArrangement = Arrangement.spacedBy(Space.medium),
            ) {
                TextButton(onClick = back, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(Res.string.back))
                }
                PageHeading(title)
                when (state.stage) {
                    ConversationStage.Consent -> {
                        Text(stringResource(Res.string.chat_consent))
                        SupportingText(stringResource(Res.string.chat_consent_choice))
                        when (val action = state.consentAction) {
                            null -> {
                                Text(
                                    stringResource(Res.string.chat_consent_checking),
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            ConversationAction.Retry -> {
                                if (state.error.isNullOrBlank()) {
                                    SupportingText(stringResource(Res.string.chat_consent_offline))
                                }
                                PrimaryAction(stringResource(Res.string.retry)) { onAction(action) }
                            }
                            else -> PrimaryAction(stringResource(Res.string.chat_accept)) { onAction(action) }
                        }
                    }
                    ConversationStage.Idle -> {
                        Bubble(stringResource(Res.string.chat_reply), stringResource(Res.string.chat_prompt))
                        SupportingText(stringResource(Res.string.chat_how))
                    }
                    ConversationStage.Recording, ConversationStage.VoiceDraft -> VoicePanel(state, onAction)
                    ConversationStage.Sending, ConversationStage.Processing -> {
                        val label = if (state.stage == ConversationStage.Sending) {
                            Res.string.chat_sending
                        } else Res.string.chat_processing
                        Text(stringResource(label), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        SecondaryAction(Res.string.chat_cancel_turn) { onAction(ConversationAction.Cancel) }
                    }
                    ConversationStage.Completed -> Reply(state, onAction)
                    ConversationStage.Error -> {
                        Text(
                            state.error ?: stringResource(Res.string.chat_error_body),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (state.canRetry) {
                            PrimaryAction(stringResource(Res.string.retry)) { onAction(ConversationAction.Retry) }
                            SecondaryAction(Res.string.chat_cancel_retry) { onAction(ConversationAction.Cancel) }
                        }
                    }
                }
                // A failed playback must leave the reply and the draft available.
                if (state.stage != ConversationStage.Error && !state.error.isNullOrBlank()) {
                    Text(
                        state.error,
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (state.showComposer) MessageComposer(state, onAction)
            }
        }
    }
}

@Composable
private fun MessageComposer(state: ConversationUiState, onAction: (ConversationAction) -> Unit) {
    if (state.showSettings) {
        SupportingText(stringResource(
            if (state.permission == MicrophoneUiPermission.RESTRICTED) Res.string.chat_restricted
            else Res.string.chat_permission
        ))
        SecondaryAction(Res.string.chat_settings) { onAction(ConversationAction.OpenSettings) }
    }
    OutlinedTextField(
        value = state.text,
        onValueChange = { onAction(ConversationAction.TextChanged(it)) },
        label = { Text(stringResource(Res.string.chat_input)) },
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        minLines = 2,
        maxLines = 5,
        isError = state.tooLong,
        supportingText = if (state.tooLong) {
            { Text(stringResource(Res.string.chat_too_long)) }
        } else null,
    )
    if (state.text.isNotBlank()) {
        Button(
            enabled = state.canSendText,
            onClick = { onAction(ConversationAction.SendText) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(Res.string.chat_send))
        }
    } else if (state.canRecord) {
        PrimaryAction(stringResource(Res.string.chat_record)) { onAction(ConversationAction.StartRecording) }
    }
}

@Composable
private fun VoicePanel(state: ConversationUiState, onAction: (ConversationAction) -> Unit) {
    val recording = state.stage == ConversationStage.Recording
    val label = stringResource(if (recording) Res.string.chat_recording else Res.string.chat_voice_draft)
    Text(
        label,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.titleLarge,
        color = if (recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
    val seconds = state.elapsedMs.coerceAtLeast(0) / 1000
    val accessibleTime = stringResource(Res.string.chat_time, seconds / 60, seconds % 60)
    Text(
        recordingClock(state.elapsedMs),
        modifier = Modifier.clearAndSetSemantics { contentDescription = accessibleTime },
        style = MaterialTheme.typography.displaySmall,
    )
    if (recording) {
        PrimaryAction(stringResource(Res.string.chat_stop)) { onAction(ConversationAction.StopRecording) }
        SecondaryAction(Res.string.chat_cancel) { onAction(ConversationAction.Cancel) }
    } else {
        Playback(state, Res.string.chat_play_draft, onAction)
        Button(
            enabled = !state.playing,
            onClick = { onAction(ConversationAction.SendVoice) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(Res.string.chat_send_voice))
        }
        SecondaryAction(Res.string.chat_delete) { onAction(ConversationAction.Cancel) }
    }
}

@Composable
private fun Playback(
    state: ConversationUiState,
    label: StringResource,
    onAction: (ConversationAction) -> Unit,
) {
    if (state.canPlay || state.playing) {
        SecondaryAction(if (state.playing) Res.string.chat_pause else label) {
            onAction(ConversationAction.TogglePlayback)
        }
    }
}

@Composable
private fun Reply(state: ConversationUiState, onAction: (ConversationAction) -> Unit) {
    if (state.transcript.isNotBlank()) {
        Bubble(stringResource(Res.string.chat_transcript), state.transcript, fromUser = true)
    }
    Bubble(stringResource(Res.string.chat_reply), state.reply)
    Playback(state, Res.string.chat_play, onAction)
    if (state.corrections.isNotEmpty()) {
        var expanded by remember(state.corrections) { mutableStateOf(false) }
        val text = if (expanded) stringResource(Res.string.chat_hide)
            else stringResource(Res.string.chat_corrections, state.corrections.size)
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(text)
        }
        if (expanded) {
            for (item in state.corrections) {
                HorizontalDivider()
                Bubble(stringResource(Res.string.chat_original), item.original, fromUser = true)
                Bubble(stringResource(Res.string.chat_corrected), item.corrected)
                SupportingText(item.explanation)
            }
        }
    }
}

@Composable
private fun Bubble(speaker: String, message: String, fromUser: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.extraLarge,
        color = if (fromUser) colors.surfaceVariant else colors.primaryContainer,
        contentColor = if (fromUser) colors.onSurfaceVariant else colors.onPrimaryContainer,
    ) {
        Column(
            Modifier.padding(Space.medium),
            verticalArrangement = Arrangement.spacedBy(Space.small),
        ) {
            Text(speaker, style = MaterialTheme.typography.labelLarge)
            Text(message, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun SecondaryAction(label: StringResource, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}
