package tutor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.ui.tooling.preview.Preview
import tutor.domain.AppError
import tutor.domain.ReviewRepository
import tutor.model.Grade
import tutor.model.ReviewCard
import tutor.model.ReviewDeck
import tutor.strings.*
import tutor.ui.PageHeading
import tutor.ui.Space
import tutor.ui.SupportingText
import tutor.ui.TutorTheme

@Composable
internal fun ReviewEntry(repository: ReviewRepository, onBack: () -> Unit) {
    key(repository) {
        val scope = rememberCoroutineScope()
        val holder = remember { ReviewStateHolder(repository, scope) }
        DisposableEffect(holder) { onDispose(holder::close) }
        val state by holder.state.collectAsState()
        ReviewScreen(state, holder::dispatch, onBack)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ReviewScreen(state: ReviewUiState, dispatch: (ReviewAction) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val title = stringResource(Res.string.review_title)
    val deck = state.deck
    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 540.dp).fillMaxSize().semantics { paneTitle = title }
                    .verticalScroll(rememberScrollState()).padding(Space.large),
                verticalArrangement = Arrangement.spacedBy(Space.medium),
            ) {
                TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(Res.string.review_back))
                }
                PageHeading(title)
                ReviewStatus(state)
                if (deck.pendingCount > 0) {
                    OutlinedButton(
                        onClick = { dispatch(ReviewAction.Retry) },
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(stringResource(Res.string.review_sync)) }
                }
                val card = state.card
                if (card != null) {
                    Text(
                        stringResource(Res.string.review_due, deck.due.size),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    ReviewPrompt(card, state, dispatch)
                    if (deck.due.size > 1) OtherCards(state, dispatch)
                } else if (!state.busy && deck.pendingCount == 0) {
                    when {
                        state.error == null && deck.loaded -> PageHeading(stringResource(Res.string.review_empty))
                        state.error == AppError.Offline -> SupportingText(stringResource(Res.string.review_no_cache))
                    }
                }
                if (!state.busy && state.error != AppError.Unauthorized && state.error != AppError.PermissionDenied) {
                    TextButton(
                        onClick = { dispatch(ReviewAction.Refresh) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(stringResource(Res.string.review_refresh)) }
                }
            }
        }
    }
}

@Composable
private fun ReviewStatus(state: ReviewUiState) {
    val deck = state.deck
    Column(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Space.small),
    ) {
        if (state.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!deck.loaded) Text(stringResource(Res.string.review_loading))
        }
        if (state.error != null) {
            val label = when (state.error) {
                AppError.Offline -> Res.string.review_offline
                AppError.Unauthorized, AppError.PermissionDenied -> Res.string.review_denied
                AppError.Storage -> Res.string.review_storage
                is AppError.RateLimited -> Res.string.review_limit
                else -> Res.string.review_error
            }
            Text(stringResource(label), color = MaterialTheme.colorScheme.error)
        }
        if (deck.changedElsewhere) Text(stringResource(Res.string.review_changed))
        if (deck.pendingCount > 0) {
            Text(stringResource(Res.string.review_pending, deck.pendingCount))
        } else if (deck.lastConfirmedDueUtc != null) {
            val utc = deck.lastConfirmedDueUtc.orEmpty().take(16).replace('T', ' ') + " UTC"
            SupportingText(stringResource(Res.string.review_confirmed, utc))
        }
    }
}

@Composable
private fun ReviewPrompt(card: ReviewCard, state: ReviewUiState, dispatch: (ReviewAction) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(
            Modifier.padding(Space.large),
            verticalArrangement = Arrangement.spacedBy(Space.medium),
        ) {
            Text(stringResource(Res.string.review_prompt), style = MaterialTheme.typography.labelLarge)
            Text(card.prompt, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (state.revealed) {
                HorizontalDivider()
                Text(stringResource(Res.string.review_answer), Modifier.semantics { heading() })
                Text(card.answer, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (card.explanation.isNotBlank()) {
                    Text(stringResource(Res.string.review_explanation), style = MaterialTheme.typography.labelLarge)
                    Text(card.explanation)
                }
            }
        }
    }
    if (!state.revealed) {
        Button(
            enabled = !state.busy,
            onClick = { dispatch(ReviewAction.Reveal(card)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text(stringResource(Res.string.review_reveal)) }
    } else {
        Text(stringResource(Res.string.review_question), style = MaterialTheme.typography.titleMedium)
        Grade.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.small)) {
                pair.forEach { grade ->
                    val label = when (grade) {
                        Grade.AGAIN -> Res.string.review_again
                        Grade.HARD -> Res.string.review_hard
                        Grade.GOOD -> Res.string.review_good
                        Grade.EASY -> Res.string.review_easy
                    }
                    FilledTonalButton(
                        enabled = state.canGrade,
                        onClick = { dispatch(ReviewAction.Rate(card, grade)) },
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                    ) { Text(stringResource(label)) }
                }
            }
        }
    }
}

@Composable
private fun OtherCards(state: ReviewUiState, dispatch: (ReviewAction) -> Unit) {
    var expanded by remember(state.card) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(if (expanded) Res.string.review_hide else Res.string.review_more))
    }
    if (expanded) {
        for (card in state.deck.due) {
            if (card == state.card) continue
            OutlinedButton(
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                onClick = { dispatch(ReviewAction.Select(card)) },
            ) { Text(card.prompt) }
        }
    }
}

@Preview
@Composable
private fun AnswerPreview() {
    val card = ReviewCard("example", "I go there yesterday.", "I went there yesterday.", "Use the past simple.", 1)
    TutorTheme(darkMode = false) {
        ReviewScreen(ReviewUiState(ReviewDeck(listOf(card), loaded = true), revealed = true), {}, {})
    }
}

@Preview
@Composable
private fun PendingPreview() {
    TutorTheme(darkMode = true) {
        ReviewScreen(
            ReviewUiState(deck = ReviewDeck(pendingCount = 1, loaded = true), error = AppError.Offline),
            {},
            {},
        )
    }
}
