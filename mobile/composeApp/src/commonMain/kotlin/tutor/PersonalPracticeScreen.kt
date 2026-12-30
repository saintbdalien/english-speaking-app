package tutor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tutor.domain.PersonalAnswer
import tutor.domain.PersonalSpeech
import tutor.domain.PersonalTurn
import tutor.domain.PersonalTutor
import tutor.ui.Space

private data class Exchange(val user: String, val answer: PersonalAnswer)

@Composable
internal fun PersonalPracticeScreen(tutor: PersonalTutor, speech: PersonalSpeech) {
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var exchanges by remember { mutableStateOf<List<Exchange>>(emptyList()) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(tutor, attempt) {
        if (attempt == 0) return@LaunchedEffect
        preparing = true
        ready = try { tutor.prepare() } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { false }
        preparing = false
        if (!ready) error = "Не удалось загрузить локальные модели. Проверьте сеть и свободное место."
        else error = null
    }
    DisposableEffect(speech) { onDispose { speech.stop() } }

    fun submit(value: String) {
        val text = value.trim()
        if (!ready || busy || text.isEmpty() || text.length > 500) return
        busy = true
        error = null
        draft = ""
        scope.launch {
            try {
                val history = exchanges.takeLast(3).map { PersonalTurn(it.user, it.answer.reply) }
                val answer = tutor.answer(text, history)
                exchanges = exchanges + Exchange(text, answer)
                if (!speech.speakEnglish(answer.reply)) {
                    error = "Ответ готов, но локальный английский голос недоступен."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                draft = text
                error = "Не удалось получить ответ от локальной модели. Попробуйте снова."
            } finally {
                busy = false
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.safeDrawingPadding().widthIn(max = 600.dp).fillMaxSize().padding(Space.large),
            verticalArrangement = Arrangement.spacedBy(Space.medium),
        ) {
            Text("English Speaking", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Разговор обрабатывается на телефоне; история не сохраняется после закрытия приложения. Первый запуск загружает модели (~1,5 ГБ).",
                style = MaterialTheme.typography.bodyMedium)
            when {
                preparing -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Подготовка Qwen и Whisper. Не закрывайте приложение.")
                }
                !ready -> Button(onClick = { attempt++ }) {
                    Text(if (attempt == 0) "Скачать модели (~1,5 ГБ)" else "Попробовать снова")
                }
            }
            if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Space.medium),
            ) {
                if (exchanges.isEmpty()) Text("Расскажите о своём дне по-английски или задайте вопрос.")
                exchanges.forEach { exchange ->
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text(exchange.user, Modifier.fillMaxWidth().padding(Space.medium))
                    }
                    Text(exchange.answer.reply, style = MaterialTheme.typography.bodyLarge)
                    exchange.answer.correction?.let { correction ->
                        Text("${correction.original} → ${correction.corrected}\n${correction.explanation}",
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(500) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Ваш ответ на английском") },
                enabled = ready && !busy && !listening,
                minLines = 2,
                maxLines = 4,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Space.small)) {
                Button(onClick = { submit(draft) }, enabled = ready && !busy && !listening && draft.isNotBlank()) {
                    Text(if (busy && !listening) "Думаю…" else "Отправить")
                }
                OutlinedButton(onClick = {
                    listening = true
                    error = null
                    scope.launch {
                        try { submit(speech.recognizeEnglish()) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = "Не удалось распознать речь локально. Можно ввести текст." }
                        finally { listening = false }
                    }
                }, enabled = ready && !busy && !listening) {
                    Text(if (listening) "Слушаю (10 с)…" else "Говорить")
                }
            }
            TextButton(onClick = {
                speech.stop()
                exchanges = emptyList()
                draft = ""
                error = null
            }) { Text("Новый разговор") }
        }
    }
}
