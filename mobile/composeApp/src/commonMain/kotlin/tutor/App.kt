package tutor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tutor.domain.PracticeProgressRepository
import tutor.domain.PersonalTutor
import tutor.domain.PersonalSpeech
import tutor.strings.*
import tutor.ui.PageHeading
import tutor.ui.PrimaryAction
import tutor.ui.Space
import tutor.ui.SupportingText
import tutor.ui.TutorTheme

@Composable
fun App(personalTutor: PersonalTutor? = null, personalSpeech: PersonalSpeech? = null, foreground: Boolean = true,
    initialCorrections: Boolean = true, onCorrectionsChanged: (Boolean) -> Unit = {}) {
    if (personalTutor != null && personalSpeech != null) {
        TutorTheme { PersonalPracticeScreen(personalTutor, personalSpeech, foreground, initialCorrections, onCorrectionsChanged) }
    } else TutorTheme { PracticeShell() }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PracticeShell(repository: PracticeProgressRepository? = null) {
    var route by rememberSaveable { mutableStateOf(Screen.Welcome.name) }
    val screen = Screen.valueOf(route)
    val back = screen.back
    BackHandler(enabled = back != null) { back?.let { route = it.name } }
    val forward = { route = screen.next.name }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        key(screen) {
            val title = stringResource(when (screen) {
                Screen.Welcome -> Res.string.app_name
                Screen.Home -> Res.string.home_title
                Screen.Question -> Res.string.first
                Screen.FollowUp -> Res.string.second
                Screen.Summary -> Res.string.summary
            })
            Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = 540.dp).fillMaxSize().semantics { paneTitle = title }
                        .verticalScroll(rememberScrollState()).padding(Space.large),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Space.medium),
                ) {
                    when (screen) {
                        Screen.Welcome -> Welcome(forward)
                        Screen.Home -> Home(repository, forward)
                        Screen.Question, Screen.FollowUp -> Prompt(
                            first = screen == Screen.Question,
                            onNext = forward,
                            onBack = { route = back?.name ?: Screen.Home.name },
                        )
                        Screen.Summary -> Summary(forward)
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.Welcome(onStart: () -> Unit) {
    Text(
        stringResource(Res.string.app_name),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.weight(1f))
    ConversationArt()
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Space.medium),
    ) {
        PageHeading(stringResource(Res.string.welcome_heading))
        SupportingText(stringResource(Res.string.welcome_body))
    }
    Spacer(Modifier.weight(1f))
    PrimaryAction(stringResource(Res.string.welcome_cta), onStart)
    Text(
        stringResource(Res.string.privacy),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ColumnScope.Prompt(first: Boolean, onNext: () -> Unit, onBack: () -> Unit) {
    TextButton(onClick = onBack, modifier = Modifier.align(Alignment.Start).heightIn(min = 48.dp)) {
        Text(stringResource(Res.string.back))
    }
    Spacer(Modifier.weight(1f))
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Space.medium),
    ) {
        Text(
            stringResource(if (first) Res.string.first else Res.string.second),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleMedium,
        )
        PageHeading(stringResource(if (first) Res.string.first_prompt else Res.string.second_prompt))
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(Space.large),
                verticalArrangement = Arrangement.spacedBy(Space.small),
            ) {
                Text(stringResource(Res.string.hint), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(if (first) Res.string.first_hint else Res.string.second_hint),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        SupportingText(stringResource(Res.string.session_note))
    }
    Spacer(Modifier.weight(1f))
    PrimaryAction(stringResource(if (first) Res.string.next_question else Res.string.finish), onNext)
}

@Composable
private fun ColumnScope.Summary(done: () -> Unit) {
    Spacer(Modifier.weight(1f))
    ConversationArt()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.medium)) {
        PageHeading(stringResource(Res.string.summary))
        SupportingText(stringResource(Res.string.recap))
    }
    Spacer(Modifier.weight(1f))
    PrimaryAction(stringResource(Res.string.done), done)
}
