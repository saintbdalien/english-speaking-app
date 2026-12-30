package tutor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.Font
import tutor.domain.PersonalAnswer
import tutor.domain.PersonalSpeech
import tutor.domain.PersonalTurn
import tutor.domain.PersonalTutor
import tutor.domain.findCorrectionRange
import tutor.strings.Res
import tutor.strings.manrope

private val ink = Color(0xFF171923)
private val muted = Color(0xFF697386)
private val canvas = Color(0xFFF7F8FC)
private val violet = Color(0xFF5C46C7)
private val softViolet = Color(0xFFF0EDFF)
private val line = Color(0xFFE7E9F0)
private val mistakeRed = Color(0xFFC93648)
private val correctionGreen = Color(0xFF187A4E)

private data class Exchange(val user: String, val answer: PersonalAnswer)

@Composable
internal fun PersonalPracticeScreen(tutor: PersonalTutor, speech: PersonalSpeech) {
    val font = FontFamily(Font(Res.font.manrope))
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
        error = if (ready) null else "Не удалось загрузить локальные модели. Проверьте сеть и свободное место."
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

    Surface(Modifier.fillMaxSize(), color = canvas, contentColor = ink) {
        Column(
            Modifier.safeDrawingPadding().widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Header(font)
            if (!ready) {
                PreparationCard(font, preparing, attempt) { attempt++ }
            }
            if (error != null) {
                Surface(shape = RoundedCornerShape(16.dp), color = Color(0xFFFFECEE)) {
                    Text(error.orEmpty(), Modifier.fillMaxWidth().padding(14.dp), fontFamily = font,
                        color = mistakeRed, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (exchanges.isEmpty()) WelcomeCard(font, ready)
                exchanges.forEach { exchange ->
                    LearnerCard(exchange, font)
                    TutorCard(exchange.answer.reply, font)
                    exchange.answer.correction?.let { correction ->
                        CorrectionCard(correction.original, correction.corrected, correction.explanation, font)
                    }
                }
            }
            Composer(
                font = font,
                draft = draft,
                onDraft = { draft = it.take(500) },
                ready = ready,
                busy = busy,
                listening = listening,
                onSubmit = { submit(draft) },
                onSpeak = {
                    listening = true
                    error = null
                    scope.launch {
                        try { submit(speech.recognizeEnglish()) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = "Не удалось распознать речь локально. Можно ввести текст." }
                        finally { listening = false }
                    }
                },
                onNew = {
                    speech.stop()
                    exchanges = emptyList()
                    draft = ""
                    error = null
                },
            )
        }
    }
}

@Composable
private fun Header(font: FontFamily) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(15.dp)).background(violet), contentAlignment = Alignment.Center) {
            Text("Aa", color = Color.White, fontFamily = font, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
        }
        Column(Modifier.weight(1f)) {
            Text("English Speaking", color = ink, fontFamily = font, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleLarge)
            Text("Практика без давления", color = muted, fontFamily = font,
                style = MaterialTheme.typography.bodySmall)
        }
        Surface(color = softViolet, shape = RoundedCornerShape(100.dp)) {
            Text("НА ТЕЛЕФОНЕ", Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                color = violet, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 10.sp)
        }
    }
}

@Composable
private fun PreparationCard(font: FontFamily, preparing: Boolean, attempt: Int, onPrepare: () -> Unit) {
    Surface(shape = RoundedCornerShape(22.dp), color = Color.White, shadowElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Начнём разговор?", color = ink, fontFamily = font, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium)
            Text("Один раз загрузим Qwen и Whisper (~1,5 ГБ). После этого разговор работает без сети.",
                color = muted, fontFamily = font, style = MaterialTheme.typography.bodyMedium)
            if (preparing) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = violet)
                Text("Загружаем модели. Не закрывайте приложение.", color = muted, fontFamily = font,
                    style = MaterialTheme.typography.bodySmall)
            } else {
                Button(onClick = onPrepare, shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = violet), modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (attempt == 0) "Скачать модели" else "Попробовать снова", fontFamily = font,
                        fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun WelcomeCard(font: FontFamily, ready: Boolean) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (ready) "Ваш собеседник готов ✨" else "Скоро поговорим ✨",
            color = ink, fontFamily = font, fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.headlineSmall)
        Text("Расскажите о своём дне или задайте вопрос по-английски. Ошибки покажем бережно и понятно.",
            color = muted, fontFamily = font, style = MaterialTheme.typography.bodyLarge)
        Surface(shape = RoundedCornerShape(18.dp), color = softViolet) {
            Text("Например: Yesterday I went to the park.", Modifier.fillMaxWidth().padding(16.dp),
                color = ink, fontFamily = font, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun LearnerCard(exchange: Exchange, font: FontFamily) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("ВЫ", color = muted, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        Surface(shape = RoundedCornerShape(20.dp), color = softViolet) {
            val range = exchange.answer.correction?.let { findCorrectionRange(exchange.user, it.original) }
            val styled = buildAnnotatedString {
                append(exchange.user)
                if (range != null) addStyle(
                    SpanStyle(color = mistakeRed, textDecoration = TextDecoration.Underline,
                        fontWeight = FontWeight.Bold), range.first, range.last + 1,
                )
            }
            Text(styled, Modifier.padding(16.dp), color = ink, fontFamily = font,
                style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun TutorCard(reply: String, font: FontFamily) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("СОБЕСЕДНИК", color = muted, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        Surface(shape = RoundedCornerShape(20.dp), color = Color.White, shadowElevation = 1.dp) {
            Text(reply, Modifier.fillMaxWidth().padding(16.dp), color = ink, fontFamily = font,
                style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun CorrectionCard(original: String, corrected: String, explanation: String, font: FontFamily) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.White)
            .border(1.dp, line, RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("ПОДСКАЗКА", color = violet, fontFamily = font, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("БЫЛО", color = muted, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text(original, color = mistakeRed, fontFamily = font, fontWeight = FontWeight.SemiBold,
                    textDecoration = TextDecoration.Underline, style = MaterialTheme.typography.bodyLarge)
            }
            Text("→", color = muted, fontFamily = font)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("ЛУЧШЕ", color = muted, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text(corrected, color = correctionGreen, fontFamily = font, fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyLarge)
            }
        }
        Text(explanation, color = ink, fontFamily = font, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Composer(
    font: FontFamily,
    draft: String,
    onDraft: (String) -> Unit,
    ready: Boolean,
    busy: Boolean,
    listening: Boolean,
    onSubmit: () -> Unit,
    onSpeak: () -> Unit,
    onNew: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = draft,
            onValueChange = onDraft,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Напишите по-английски…", color = muted, fontFamily = font) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink, fontFamily = font),
            enabled = ready && !busy && !listening,
            minLines = 2,
            maxLines = 4,
            shape = RoundedCornerShape(18.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = violet, unfocusedBorderColor = line,
                focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
            ),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onSubmit, enabled = ready && !busy && !listening && draft.isNotBlank(),
                modifier = Modifier.weight(1f).heightIn(min = 52.dp), shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = violet)) {
                Text(if (busy && !listening) "Думаю…" else "Отправить", fontFamily = font, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onClick = onSpeak, enabled = ready && !busy && !listening,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp), shape = RoundedCornerShape(16.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, violet)) {
                Text(if (listening) "Слушаю…" else "Говорить", color = violet,
                    fontFamily = font, fontWeight = FontWeight.Bold)
            }
        }
        TextButton(onClick = onNew, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Начать новый разговор", color = muted, fontFamily = font, fontWeight = FontWeight.SemiBold)
        }
    }
}
