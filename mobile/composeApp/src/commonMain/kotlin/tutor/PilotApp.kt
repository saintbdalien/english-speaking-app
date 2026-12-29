package tutor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tutor.strings.Res
import tutor.strings.review_title
import tutor.ui.TutorTheme

/** Internal pilot credentials remain in memory; authentication is delivered in T015. */
@Composable
internal fun PilotApp(
    connect: (String, String, String) -> AppGraph,
    consentChanged: (Boolean) -> Unit,
    openSettings: () -> Unit,
    disconnect: () -> Unit = {},
    foreground: Boolean = true,
) {
    var graph by remember { mutableStateOf<AppGraph?>(null) }
    var origin by remember { mutableStateOf("") }
    var account by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var guest by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    val active = graph
    TutorTheme {
        if (active != null) {
            val holder = remember(active) {
                ConversationStateHolder(active.session.conversation(active.audio.store), active.audio, scope, consentChanged)
            }
            var signingOut by remember(active) { mutableStateOf(false) }
            var reviewing by remember(active) { mutableStateOf(false) }
            DisposableEffect(holder) {
                onDispose {
                    holder.close()
                    active.close()
                    consentChanged(false)
                }
            }
            LaunchedEffect(holder, foreground, reviewing) {
                if (foreground && !reviewing) holder.onScreenStarted() else holder.onScreenStopped()
                if (!foreground) reviewing = false
            }
            val state by holder.state.collectAsState()
            if (reviewing && foreground) {
                ReviewEntry(active.session.reviews) { reviewing = false }
            } else {
                Column(Modifier.fillMaxSize()) {
                    val ready = state.stage == ConversationStage.Idle || state.stage == ConversationStage.Completed
                    if (ready && !state.playing && state.text.isBlank()) {
                        TextButton(
                            onClick = { reviewing = true },
                            enabled = foreground && !signingOut,
                            modifier = Modifier.statusBarsPadding().padding(horizontal = 24.dp),
                        ) { Text(stringResource(Res.string.review_title)) }
                    }
                    Box(Modifier.weight(1f)) {
                        ConversationScreen(state) { action ->
                            if (signingOut) return@ConversationScreen
                            when (action) {
                                ConversationAction.Back -> {
                                    signingOut = true
                                    scope.launch {
                                        holder.closeAndJoin()
                                        try {
                                            active.session.clearCache()
                                            account = ""
                                        } catch (_: Exception) {
                                            error = "Local history could not be cleared. Clear app data in settings."
                                        }
                                        token = ""
                                        graph = null
                                        disconnect()
                                    }
                                }
                                ConversationAction.OpenSettings -> openSettings()
                                else -> holder.dispatch(action)
                            }
                        }
                    }
                }
            }
        } else if (guest) {
            Column {
                TextButton(onClick = { guest = false }) { Text("Connect to pilot") }
                Box(Modifier.weight(1f)) { PracticeShell() }
            }
        } else {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("English Speaking", style = MaterialTheme.typography.headlineMedium)
                    Text("Mobile pilot", style = MaterialTheme.typography.titleLarge)
                    Text("Use the server address, account ID and temporary access token supplied for your pilot session.")
                    OutlinedTextField(origin, { origin = it }, label = { Text("HTTPS server address") }, singleLine = true)
                    OutlinedTextField(account, { account = it }, label = { Text("Account ID") }, singleLine = true)
                    OutlinedTextField(token, { token = it }, label = { Text("Temporary access token") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(enabled = origin.startsWith("https://") && account.isNotBlank() && token.isNotBlank(), onClick = {
                        try {
                            val issuedToken = token.trim()
                            graph = connect(origin.trim(), account.trim(), issuedToken)
                            token = ""
                            error = null
                        } catch (_: IllegalArgumentException) {
                            error = "Check the server address and account ID."
                        }
                    }) { Text("Connect") }
                    TextButton(onClick = { guest = true }) { Text("Explore without an account") }
                }
            }
        }
    }
}
