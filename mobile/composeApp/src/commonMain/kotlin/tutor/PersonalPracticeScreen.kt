package tutor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.Image
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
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
import org.jetbrains.compose.resources.painterResource
import tutor.domain.PersonalAnswer
import tutor.domain.PersonalSpeech
import tutor.domain.PersonalTurn
import tutor.domain.PersonalTutor
import tutor.domain.findCorrectionRange
import tutor.strings.Res
import tutor.strings.manrope
import tutor.strings.alien_mascot

private val ink = Color(0xFFF4FFF3)
private val muted = Color(0xFFA8BDB8)
private val canvas = Color(0xFF050B0E)
private val alienGreen = Color(0xFFB4FF6A)
private val softGreen = Color(0xFF193329)
private val panel = Color(0xFF101A1D)
private val panelRaised = Color(0xFF17272A)
private val line = Color(0xFF2B4343)
private val mistakeRed = Color(0xFFFF7B88)
private val correctionGreen = Color(0xFFB8FF86)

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
                Surface(shape = RoundedCornerShape(16.dp), color = Color(0xFF3B2028)) {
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
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(softGreen)
            .border(1.dp, alienGreen.copy(alpha = 0.45f), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
            Image(painterResource(Res.drawable.alien_mascot), contentDescription = "Инопланетный наставник",
                modifier = Modifier.size(43.dp))
        }
        Column(Modifier.weight(1f)) {
            Text("English Speaking", color = ink, fontFamily = font, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text("Твоя космическая практика", color = muted, fontFamily = font,
                style = MaterialTheme.typography.bodySmall)
        }
        Surface(color = softGreen, shape = RoundedCornerShape(100.dp)) {
            Text("● ЛОКАЛЬНО", Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                color = alienGreen, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 10.sp)
        }
    }
}

@Composable
private fun PreparationCard(font: FontFamily, preparing: Boolean, attempt: Int, onPrepare: () -> Unit) {
    Surface(modifier = Modifier.border(1.dp, line, RoundedCornerShape(22.dp)),
        shape = RoundedCornerShape(22.dp), color = panelRaised) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Запустить корабль?", color = ink, fontFamily = font, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium)
            Text("Один раз загрузим Qwen и Whisper (~1,5 ГБ). После этого разговор работает без сети.",
                color = muted, fontFamily = font, style = MaterialTheme.typography.bodyMedium)
            if (preparing) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = alienGreen)
                Text("Загружаем модели. Не закрывайте приложение.", color = muted, fontFamily = font,
                    style = MaterialTheme.typography.bodySmall)
            } else {
                GlassButton(if (attempt == 0) "Скачать модели" else "Попробовать снова",
                    font, onPrepare, enabled = true, primary = true, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun WelcomeCard(font: FontFamily, ready: Boolean) {
    Box(
        Modifier.fillMaxWidth().height(238.dp).clip(RoundedCornerShape(25.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF162B2D), Color(0xFF0B171B))))
            .border(1.dp, line, RoundedCornerShape(25.dp)),
    ) {
        SpaceShipBackdrop(Modifier.fillMaxSize())
        Column(Modifier.fillMaxWidth(0.69f).align(Alignment.TopStart).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(if (ready) "На связи с другой галактикой" else "Готовим связь с галактикой",
                color = alienGreen, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            Text("Говори свободно.", color = ink, fontFamily = font, fontWeight = FontWeight.ExtraBold,
                style = MaterialTheme.typography.headlineSmall)
            Text("Я подсвечу ошибки и помогу сказать лучше.", color = muted, fontFamily = font,
                style = MaterialTheme.typography.bodyMedium)
        }
        Image(painterResource(Res.drawable.alien_mascot), contentDescription = null,
            modifier = Modifier.align(Alignment.BottomEnd).size(145.dp).offset(x = 8.dp, y = 8.dp))
    }
}

@Composable
private fun SpaceShipBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        listOf(0.12f to 0.74f, 0.29f to 0.84f, 0.44f to 0.28f, 0.55f to 0.14f,
            0.83f to 0.78f, 0.91f to 0.19f).forEach { (x, y) ->
            drawCircle(Color.White.copy(alpha = 0.38f), radius = 1.4.dp.toPx(), center = Offset(w * x, h * y))
        }
        val beam = Path().apply {
            moveTo(w * 0.79f, h * 0.38f)
            lineTo(w * 0.46f, h * 0.96f)
            lineTo(w * 0.98f, h * 0.96f)
            close()
        }
        drawPath(beam, Brush.verticalGradient(listOf(alienGreen.copy(alpha = 0.19f),
            alienGreen.copy(alpha = 0.015f)), startY = h * 0.38f, endY = h))
        drawOval(Color(0xFF89C9A6).copy(alpha = 0.32f), Offset(w * 0.70f, h * 0.24f),
            Size(w * 0.18f, h * 0.15f))
        drawOval(Color(0xFF263D3E), Offset(w * 0.62f, h * 0.32f), Size(w * 0.34f, h * 0.105f))
        drawOval(alienGreen.copy(alpha = 0.7f), Offset(w * 0.62f, h * 0.32f),
            Size(w * 0.34f, h * 0.105f), style = Stroke(width = 1.5.dp.toPx()))
        listOf(0.69f, 0.79f, 0.89f).forEach { x ->
            drawCircle(alienGreen, radius = 2.dp.toPx(), center = Offset(w * x, h * 0.39f))
        }
    }
}

@Composable
private fun LearnerCard(exchange: Exchange, font: FontFamily) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("ВЫ", color = muted, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        val range = exchange.answer.correction?.let { findCorrectionRange(exchange.user, it.original) }
        Surface(shape = RoundedCornerShape(20.dp), color = panelRaised,
            border = if (range == null) null else androidx.compose.foundation.BorderStroke(1.dp, alienGreen.copy(alpha = 0.45f))) {
            val styled = buildAnnotatedString {
                append(exchange.user)
                if (range != null) addStyle(
                    SpanStyle(color = mistakeRed, textDecoration = TextDecoration.Underline,
                        fontWeight = FontWeight.Bold), range.first, range.last + 1,
                )
            }
            Column {
                Text(styled, Modifier.padding(16.dp), color = ink, fontFamily = font,
                    style = MaterialTheme.typography.bodyLarge)
                if (range != null) Box(Modifier.fillMaxWidth().height(3.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, alienGreen, Color.Transparent))))
            }
        }
    }
}

@Composable
private fun TutorCard(reply: String, font: FontFamily) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("СОБЕСЕДНИК", color = muted, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        Surface(shape = RoundedCornerShape(20.dp), color = panel) {
            Text(reply, Modifier.fillMaxWidth().padding(16.dp), color = ink, fontFamily = font,
                style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun CorrectionCard(original: String, corrected: String, explanation: String, font: FontFamily) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(softGreen)
            .border(1.dp, alienGreen.copy(alpha = 0.45f), RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(painterResource(Res.drawable.alien_mascot), contentDescription = null, modifier = Modifier.size(36.dp))
            Text("ЗЕЛЁНЫЙ ЛУЧ · ПОДСКАЗКА", color = alienGreen, fontFamily = font,
                fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
        }
        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(100.dp))
            .background(Brush.horizontalGradient(listOf(alienGreen, alienGreen.copy(alpha = 0.32f), Color.Transparent))))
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
                focusedBorderColor = alienGreen, unfocusedBorderColor = line,
                focusedContainerColor = panel, unfocusedContainerColor = panel,
                disabledContainerColor = panel, disabledBorderColor = line,
                cursorColor = alienGreen, focusedTextColor = ink, unfocusedTextColor = ink,
            ),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassButton(if (busy && !listening) "Думаю…" else "Отправить", font, onSubmit,
                enabled = ready && !busy && !listening && draft.isNotBlank(), primary = true,
                modifier = Modifier.weight(1f))
            GlassButton(if (listening) "Слушаю…" else "Говорить", font, onSpeak,
                enabled = ready && !busy && !listening, primary = false,
                modifier = Modifier.weight(1f))
        }
        TextButton(onClick = onNew, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Начать новый разговор", color = muted, fontFamily = font, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun GlassButton(
    label: String,
    font: FontFamily,
    onClick: () -> Unit,
    enabled: Boolean,
    primary: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(16.dp)
    val fill = if (primary) listOf(alienGreen.copy(alpha = 0.30f), alienGreen.copy(alpha = 0.12f))
        else listOf(Color.White.copy(alpha = 0.15f), Color.White.copy(alpha = 0.045f))
    val edge = if (primary) alienGreen.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.30f)
    Box(modifier.heightIn(min = 52.dp).alpha(if (enabled) 1f else 0.38f)
        .clip(shape).background(Brush.verticalGradient(fill)).border(1.dp, edge, shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth(0.82f).height(1.dp)
            .background(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.55f), Color.Transparent))))
        Text(label, color = if (primary) alienGreen else ink, fontFamily = font,
            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
    }
}
