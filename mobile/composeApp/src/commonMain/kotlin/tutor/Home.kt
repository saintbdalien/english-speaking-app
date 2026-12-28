package tutor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tutor.domain.AppError
import tutor.domain.PracticeProgressRepository
import tutor.strings.*
import tutor.ui.PageHeading
import tutor.ui.PrimaryAction
import tutor.ui.Space
import tutor.ui.SupportingText

@Composable
internal fun Home(repository: PracticeProgressRepository?, onStart: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    val daily by produceState<Daily>(Daily.Loading, repository, attempt) {
        value = Daily.Loading
        value = loadDaily(repository)
    }
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Space.large),
    ) {
        PageHeading(stringResource(Res.string.home_title))
        DailyCard(daily) { attempt++ }
        Column(verticalArrangement = Arrangement.spacedBy(Space.small)) {
            Text(
                stringResource(Res.string.topic),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                stringResource(Res.string.lesson_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            SupportingText(stringResource(Res.string.lesson_info))
        }
        PrimaryAction(stringResource(Res.string.start), onStart)
    }
}

@Composable
private fun DailyCard(daily: Daily, onRetry: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(Space.large).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(Space.medium),
        ) {
            Text(stringResource(Res.string.daily_goal), style = MaterialTheme.typography.titleMedium)
            when (daily) {
                Daily.Loading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(Res.string.loading))
                }
                is Daily.Failed -> {
                    val message = when (daily.error) {
                        AppError.Offline -> Res.string.offline
                        AppError.Unauthorized -> Res.string.signin
                        else -> Res.string.error
                    }
                    Text(stringResource(message))
                    OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(Res.string.retry))
                    }
                }
                Daily.Empty -> {
                    Text(stringResource(Res.string.empty_progress), style = MaterialTheme.typography.headlineSmall)
                    LinearProgressIndicator(progress = { 0f }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(Res.string.guest_hint))
                }
                is Daily.Available -> {
                    val label = stringResource(Res.string.progress_label, daily.spoken, daily.goal)
                    Text(
                        stringResource(Res.string.progress, daily.spoken, daily.goal),
                        modifier = Modifier.clearAndSetSemantics { contentDescription = label },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    LinearProgressIndicator(progress = { daily.fraction }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}
