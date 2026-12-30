package tutor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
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
import kotlin.math.hypot

private val ink = Color(0xFFF5FFF1)
private val muted = Color(0xFFA1B3A5)
private val canvas = Color(0xFF010402)
private val alienGreen = Color(0xFFB9FF4C)
private val softGreen = Color(0xFF0B1C10)
private val panel = Color(0xFF080D0A)
private val panelRaised = Color(0xFF0C160F)
private val line = Color(0xFF24472A)
private val mistakeRed = Color(0xFFFF7B88)
private val correctionGreen = Color(0xFFB8FF86)
private val LocalGlassLight = compositionLocalOf { Offset.Zero }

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
        var viewport by remember { mutableStateOf(IntSize.Zero) }
        Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }) {
            AmbientLight(Modifier.fillMaxSize())
            CompositionLocalProvider(LocalGlassLight provides Offset(viewport.width * 0.07f, viewport.height * 0.42f)) {
                Column(
                    Modifier.safeDrawingPadding().widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Header(font)
                    if (error != null) {
                        Text(error.orEmpty(), Modifier.fillMaxWidth().padding(horizontal = 10.dp), fontFamily = font,
                            color = mistakeRed, style = MaterialTheme.typography.bodyMedium)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (exchanges.isEmpty()) {
                            WelcomeScene(font, ready, preparing, attempt, { attempt++ }, Modifier.align(Alignment.Center))
                        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            exchanges.forEach { exchange ->
                                LearnerCard(exchange, font)
                                TutorCard(exchange.answer.reply, font)
                                exchange.answer.correction?.let { correction ->
                                    CorrectionCard(correction.original, correction.corrected, correction.explanation, font)
                                }
                            }
                        }
                    }
                    if (ready) Composer(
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
    }
}

@Composable
private fun Header(font: FontFamily) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Image(painterResource(Res.drawable.alien_mascot), contentDescription = "Инопланетный наставник",
                modifier = Modifier.size(40.dp))
        }
        Column(Modifier.weight(1f)) {
            Text("English Speaking", color = ink, fontFamily = font, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text("РАЗГОВОР НА ТВОЕЙ ВОЛНЕ", color = alienGreen.copy(alpha = 0.8f), fontFamily = font,
                fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Text("● локально", color = alienGreen, fontFamily = font, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
    }
}

@Composable
private fun WelcomeScene(
    font: FontFamily,
    ready: Boolean,
    preparing: Boolean,
    attempt: Int,
    onPrepare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(214.dp), contentAlignment = Alignment.Center) {
            SpaceShipBackdrop(Modifier.fillMaxSize())
            Image(painterResource(Res.drawable.alien_mascot), contentDescription = null,
                modifier = Modifier.size(166.dp).offset(y = 11.dp))
        }
        Text("Говори свободно.", color = ink, fontFamily = font, fontWeight = FontWeight.ExtraBold,
            style = MaterialTheme.typography.headlineMedium)
        Text(if (ready) "Я рядом: поговорим и мягко исправим ошибки."
            else "Наставник на твоём телефоне. Без аккаунта и сервера.",
            color = muted, fontFamily = font, style = MaterialTheme.typography.bodyMedium)
        if (!ready) {
            Spacer(Modifier.height(8.dp))
            if (preparing) {
                LinearProgressIndicator(Modifier.fillMaxWidth(0.72f), color = alienGreen,
                    trackColor = softGreen)
                Text("Загружаем модели. Не закрывайте приложение.", color = muted, fontFamily = font,
                    style = MaterialTheme.typography.bodySmall)
            } else {
                GlassButton(if (attempt == 0) "Начать · загрузить модели" else "Попробовать снова",
                    font, onPrepare, enabled = true, primary = true, modifier = Modifier.fillMaxWidth(0.82f))
                Text("Qwen + Whisper · ~1,5 ГБ · затем без сети", color = muted.copy(alpha = 0.82f),
                    fontFamily = font, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun AmbientLight(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawRect(Brush.radialGradient(
            listOf(alienGreen.copy(alpha = 0.115f), Color.Transparent),
            center = Offset(size.width * 0.07f, size.height * 0.42f), radius = size.width * 1.08f,
        ))
    }
}

@Composable
private fun SpaceShipBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawCircle(Brush.radialGradient(listOf(alienGreen.copy(alpha = 0.22f), Color.Transparent),
            center = Offset(w * 0.5f, h * 0.56f), radius = w * 0.50f),
            radius = w * 0.50f, center = Offset(w * 0.5f, h * 0.56f))
        drawOval(alienGreen.copy(alpha = 0.19f), Offset(w * 0.07f, h * 0.25f),
            Size(w * 0.86f, h * 0.61f), style = Stroke(width = 1.dp.toPx()))
        listOf(0.11f to 0.20f, 0.15f to 0.72f, 0.91f to 0.64f, 0.58f to 0.08f).forEach { (x, y) ->
            drawCircle(Color.White.copy(alpha = 0.65f), radius = 1.2.dp.toPx(), center = Offset(w * x, h * y))
        }
        val beam = Path().apply {
            moveTo(w * 0.78f, h * 0.14f)
            lineTo(w * 0.38f, h * 0.64f)
            lineTo(w * 0.82f, h * 0.59f)
            close()
        }
        drawPath(beam, Brush.linearGradient(listOf(alienGreen.copy(alpha = 0.19f), Color.Transparent),
            start = Offset(w * 0.78f, h * 0.14f), end = Offset(w * 0.46f, h * 0.65f)))
        drawOval(Color(0xFF071C0C), Offset(w * 0.68f, h * 0.12f), Size(w * 0.21f, h * 0.055f))
        drawOval(alienGreen.copy(alpha = 0.8f), Offset(w * 0.68f, h * 0.12f),
            Size(w * 0.21f, h * 0.055f), style = Stroke(width = 1.dp.toPx()))
        drawCircle(alienGreen, radius = 1.6.dp.toPx(), center = Offset(w * 0.785f, h * 0.15f))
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
        val inputShape = RoundedCornerShape(24.dp)
        Box(Modifier.fillMaxWidth().shadow(16.dp, inputShape,
            ambientColor = alienGreen.copy(alpha = 0.11f), spotColor = alienGreen.copy(alpha = 0.11f))
            .clip(inputShape)
            .background(Brush.verticalGradient(listOf(Color(0xB70A170D), Color(0xA9020704))))
            .border(1.dp, alienGreen.copy(alpha = 0.20f), inputShape)) {
            GlassGlint(Modifier.matchParentSize())
            BasicTextField(
                value = draft,
                onValueChange = onDraft,
                enabled = ready && !busy && !listening,
                modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp).padding(horizontal = 18.dp, vertical = 17.dp),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink, fontFamily = font),
                cursorBrush = SolidColor(alienGreen),
                maxLines = 4,
                decorationBox = { inner ->
                    Box {
                        if (draft.isEmpty()) Text("Напишите по-английски…", color = muted,
                            fontFamily = font, style = MaterialTheme.typography.bodyLarge)
                        inner()
                    }
                },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassButton(if (busy && !listening) "Думаю…" else "Отправить", font, onSubmit,
                enabled = ready && !busy && !listening && draft.isNotBlank(), primary = true,
                modifier = Modifier.weight(1f))
            GlassButton(if (listening) "Слушаю…" else "Говорить", font, onSpeak,
                enabled = ready && !busy && !listening, primary = false,
                modifier = Modifier.weight(1f))
        }
        TextButton(onClick = onNew, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Новый разговор", color = muted, fontFamily = font,
                fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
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
    val shape = RoundedCornerShape(19.dp)
    val fill = if (primary) listOf(Color(0xD0183C1F), Color(0xB606160B))
        else listOf(Color(0xA60D2013), Color(0x95030805))
    val edge = alienGreen.copy(alpha = if (primary) 0.40f else 0.22f)
    Box(modifier.heightIn(min = 54.dp)
        .shadow(if (primary) 19.dp else 13.dp, shape,
            ambientColor = alienGreen.copy(alpha = if (primary) 0.38f else 0.12f),
            spotColor = alienGreen.copy(alpha = if (primary) 0.32f else 0.10f))
        .alpha(if (enabled) 1f else 0.54f)
        .clip(shape).background(Brush.verticalGradient(fill))
        .border(1.dp, edge, shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        GlassGlint(Modifier.matchParentSize())
        Text(label, color = if (primary) alienGreen else ink, fontFamily = font,
            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun GlassGlint(modifier: Modifier = Modifier) {
    val source = LocalGlassLight.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    Canvas(modifier.onGloballyPositioned { origin = it.positionInRoot() }) {
        if (source == Offset.Zero || size.width == 0f || size.height == 0f) return@Canvas
        val local = source - origin
        val nearest = Offset(local.x.coerceIn(0f, size.width), local.y.coerceIn(0f, size.height))
        val distance = hypot(local.x - nearest.x, local.y - nearest.y)
        val strength = 0.17f / (1f + distance / (size.height * 5f))
        val radius = size.width * 0.055f
        drawCircle(
            Brush.radialGradient(listOf(Color.White.copy(alpha = strength), Color.Transparent),
                center = nearest, radius = radius),
            radius = radius, center = nearest,
        )
    }
}
