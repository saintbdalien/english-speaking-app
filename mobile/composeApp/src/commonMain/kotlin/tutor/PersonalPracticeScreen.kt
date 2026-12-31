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
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.withTransform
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.Font
import tutor.domain.PersonalAnswer
import tutor.domain.PersonalSpeech
import tutor.domain.PersonalTurn
import tutor.domain.PersonalTutor
import tutor.domain.findCorrectionRange
import tutor.strings.Res
import tutor.strings.manrope
import tutor.strings.unbounded
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.hypot

private val ink = Color(0xFFF5FFF1)
private val muted = Color(0xFFCFC8F5)
private val canvas = Color(0xFF0E0830)
private val alienGreen = Color(0xFFC8FF5E)
private val softGreen = Color(0xFF0B1C10)
private val panel = Color(0xFF080D0A)
private val panelRaised = Color(0xFF0C160F)
private val line = Color(0xFF24472A)
private val mistakeRed = Color(0xFFFF7B88)
private val correctionGreen = Color(0xFFB8FF86)
private val LocalGlassLight = compositionLocalOf { Offset.Zero }

private data class Exchange(val id: Int, val user: String, val answer: PersonalAnswer? = null)
private enum class VoicePhase { Idle, Listening, Transcribing, Thinking, Speaking }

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
    var phase by remember { mutableStateOf(VoicePhase.Idle) }
    var conversationVersion by remember { mutableIntStateOf(0) }
    var nextExchangeId by remember { mutableIntStateOf(0) }
    var answerJob by remember { mutableStateOf<Job?>(null) }
    var recordingJob by remember { mutableStateOf<Job?>(null) }
    val conversationScroll = rememberScrollState()

    LaunchedEffect(exchanges.size, exchanges.lastOrNull()?.answer) {
        if (exchanges.isNotEmpty()) {
            withFrameNanos { }
            conversationScroll.animateScrollTo(conversationScroll.maxValue)
        }
    }

    LaunchedEffect(tutor) {
        if (tutor.hasPendingPreparation()) attempt = 1
    }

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
        phase = VoicePhase.Thinking
        error = null
        draft = ""
        val id = nextExchangeId++
        val version = conversationVersion
        val history = exchanges.takeLast(3).mapNotNull { it.answer?.let { answer -> PersonalTurn(it.user, answer.reply) } }
        exchanges = exchanges + Exchange(id, text)
        answerJob = scope.launch {
            try {
                val answer = tutor.answer(text, history)
                if (version != conversationVersion) return@launch
                exchanges = exchanges.map { if (it.id == id) it.copy(answer = answer) else it }
                phase = VoicePhase.Speaking
                val spoken = try {
                    speech.speakEnglish(answer.reply)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!spoken && version == conversationVersion) {
                    error = "Не удалось озвучить ответ. Проверь английский голос в настройках синтеза речи Android."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (version == conversationVersion) {
                    draft = text
                    exchanges = exchanges.filterNot { it.id == id }
                    error = "Не удалось получить ответ от локальной модели. Попробуйте снова."
                }
            } finally {
                if (version == conversationVersion) {
                    busy = false
                    phase = VoicePhase.Idle
                }
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = canvas, contentColor = ink) {
        if (!ready) {
            WelcomeScene(font, preparing, error) {
                error = null
                preparing = true
                attempt++
            }
            return@Surface
        }
        var viewport by remember { mutableStateOf(IntSize.Zero) }
        Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }) {
            AmbientLight(Modifier.fillMaxSize())
            VoiceAura(phase, Modifier.fillMaxSize())
            CompositionLocalProvider(LocalGlassLight provides Offset(viewport.width * 0.07f, viewport.height * 0.42f)) {
                Column(
                    Modifier.align(Alignment.Center).safeDrawingPadding().widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Header(font)
                    if (error != null) {
                        Text(error.orEmpty(), Modifier.fillMaxWidth().padding(horizontal = 10.dp), fontFamily = font,
                            color = mistakeRed, style = MaterialTheme.typography.bodyMedium)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (exchanges.isEmpty()) {
                            Text(
                                "Нажми «Говорить» или напиши сообщение. Забыл английское слово? Скажи его по-русски.",
                                Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()),
                                textAlign = TextAlign.Center, color = muted, fontFamily = font,
                            )
                        } else Column(Modifier.fillMaxSize().verticalScroll(conversationScroll),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            exchanges.forEach { exchange ->
                                key(exchange.id) {
                                    Reveal { LearnerCard(exchange, font) }
                                    if (exchange.answer == null) {
                                        Text("Собеседник думает…", color = muted, fontFamily = font,
                                            style = MaterialTheme.typography.bodyMedium)
                                    } else {
                                        exchange.answer.corrections.forEach { correction ->
                                            Reveal { CorrectionCard(correction.original, correction.corrected, correction.explanation, font) }
                                        }
                                        Reveal { TutorCard(exchange.answer.reply, font) }
                                    }
                                }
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
                        phase = phase,
                        onSubmit = { submit(draft) },
                        onSpeak = {
                            if (listening) {
                                listening = false
                                phase = VoicePhase.Transcribing
                                speech.stopListening()
                            } else {
                                listening = true
                                phase = VoicePhase.Listening
                                error = null
                                val version = conversationVersion
                                recordingJob = scope.launch {
                                    try {
                                        val recognized = speech.recognizeEnglish()
                                        if (version == conversationVersion) {
                                            listening = false
                                            submit(recognized)
                                        }
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) {
                                        if (version == conversationVersion) error = "Не удалось распознать речь локально. Можно ввести текст."
                                    } finally {
                                        if (version == conversationVersion && !busy) {
                                            listening = false
                                            phase = VoicePhase.Idle
                                        }
                                    }
                                }
                            }
                        },
                        onNew = {
                            conversationVersion++
                            answerJob?.cancel()
                            recordingJob?.cancel()
                            speech.stop()
                            exchanges = emptyList()
                            draft = ""
                            error = null
                            busy = false
                            listening = false
                            phase = VoicePhase.Idle
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Reveal(content: @Composable () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    val progress by animateFloatAsState(if (visible) 1f else 0f, animationSpec = tween(280), label = "chat arrival")
    Box(Modifier.fillMaxWidth().graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * 16.dp.toPx()
    }) { content() }
}

@Composable
private fun Header(font: FontFamily) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AlienMark(Modifier.size(40.dp))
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
private fun AlienMark(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val markScale = size.width / 512f
        withTransform({ scale(markScale, size.height / 512f, pivot = Offset.Zero) }) {
        val eye = Color(0xFF140A3D)
        val bubble = Path().apply {
            moveTo(256f, 72f)
            cubicTo(376f, 72f, 454f, 142f, 454f, 236f)
            cubicTo(454f, 334f, 362f, 394f, 276f, 408f)
            cubicTo(236f, 415f, 196f, 440f, 116f, 458f)
            cubicTo(142f, 432f, 154f, 410f, 154f, 388f)
            cubicTo(96f, 356f, 58f, 302f, 58f, 236f)
            cubicTo(58f, 142f, 136f, 72f, 256f, 72f)
            close()
        }
        drawRoundRect(Brush.radialGradient(listOf(Color(0xFF7457FF), Color(0xFF2A119E)),
            center = Offset(256f, 205f), radius = 384f),
            size = Size(512f, 512f), cornerRadius = CornerRadius(116f))
        withTransform({ translate(top = 16f) }) { drawPath(bubble, Color(0xFF14055C).copy(alpha = 0.45f)) }
        drawPath(bubble, Brush.radialGradient(colorStops = arrayOf(
            0f to Color(0xFFEDFF9E), 0.55f to Color(0xFFC8FF5E), 1f to Color(0xFF79D62E)),
            center = Offset(195f, 143f), radius = 410f))
        withTransform({ rotate(-16f, pivot = Offset(172f, 228f)) }) {
            drawOval(eye, topLeft = Offset(117f, 156f), size = Size(110f, 144f))
            drawCircle(Color.White, radius = 21f, center = Offset(190f, 200f))
            drawCircle(Color.White, radius = 9f, center = Offset(156f, 262f))
        }
        withTransform({ rotate(16f, pivot = Offset(340f, 228f)) }) {
            drawOval(eye, topLeft = Offset(285f, 156f), size = Size(110f, 144f))
            drawCircle(Color.White, radius = 21f, center = Offset(354f, 200f))
            drawCircle(Color.White, radius = 9f, center = Offset(320f, 262f))
        }
        val mouth = Path().apply {
            moveTo(208f, 312f)
            cubicTo(236f, 320f, 276f, 320f, 304f, 312f)
            cubicTo(304f, 354f, 284f, 378f, 256f, 378f)
            cubicTo(228f, 378f, 208f, 354f, 208f, 312f)
            close()
        }
        val tongue = Path().apply {
            moveTo(228f, 366f)
            cubicTo(236f, 344f, 276f, 344f, 284f, 366f)
            cubicTo(268f, 381f, 244f, 381f, 228f, 366f)
            close()
        }
        drawPath(mouth, eye)
        drawPath(tongue, Color(0xFFFF6B7A))
        }
    }
}

@Composable
private fun WelcomeScene(font: FontFamily, preparing: Boolean, error: String?, onPrepare: () -> Unit) {
    val purple = Color(0xFF140A3D)
    val titleFont = FontFamily(Font(Res.font.unbounded, weight = FontWeight.SemiBold))
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        val markSize = minOf(232.dp, maxWidth * 0.6f, (maxHeight - 475.dp).coerceAtLeast(112.dp))
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("English Speaking", color = alienGreen, fontFamily = font, fontSize = 15.sp,
                fontWeight = FontWeight.Bold)
            Column(Modifier.padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Text("Hi! How are you?", Modifier.background(Color.White, RoundedCornerShape(
                    22.dp, 22.dp, 22.dp, 4.dp)).padding(horizontal = 20.dp, vertical = 12.dp),
                    color = purple, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                    textAlign = TextAlign.Center)
                AlienMark(Modifier.size(markSize))
                Text("Говори\nсвободно.", Modifier.padding(top = 8.dp), color = Color.White,
                    fontFamily = titleFont, fontWeight = FontWeight.SemiBold, fontSize = 32.sp,
                    lineHeight = 38.sp, textAlign = TextAlign.Center)
                Text("Болтай по-английски голосом.\nБез интернета и регистрации.",
                    color = muted, fontFamily = font, fontSize = 17.sp, lineHeight = 25.sp,
                    textAlign = TextAlign.Center)
            }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (preparing) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = alienGreen, trackColor = Color(0xFF392D73))
                } else {
                    if (error != null) Text(error, color = mistakeRed, fontFamily = font, textAlign = TextAlign.Center)
                    Button(onClick = onPrepare, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                        shape = RoundedCornerShape(30.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = alienGreen, contentColor = purple)) {
                        Text(if (error == null) "Начать" else "Попробовать снова",
                            fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                }
                Text(if (preparing) "Загрузка идёт в фоне. Можно свернуть приложение."
                    else "Один раз скачаем 1,5 ГБ · лучше по Wi-Fi",
                    color = Color(0xFFB3AAE0), fontFamily = font, fontSize = 14.sp,
                    lineHeight = 20.sp, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun AmbientLight(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawRect(Brush.radialGradient(
            listOf(alienGreen.copy(alpha = 0.085f), Color.Transparent),
            center = Offset(size.width * 0.07f, size.height * 0.42f), radius = size.width * 0.62f,
        ))
    }
}

@Composable
private fun VoiceAura(phase: VoicePhase, modifier: Modifier = Modifier) {
    val target = when (phase) {
        VoicePhase.Speaking -> 1f
        VoicePhase.Thinking, VoicePhase.Transcribing -> 0.38f
        VoicePhase.Listening -> 0.16f
        VoicePhase.Idle -> 0f
    }
    val presence by animateFloatAsState(target, animationSpec = tween(650), label = "voice aura")
    val pulse = if (phase == VoicePhase.Speaking) {
        val animated by rememberInfiniteTransition(label = "voice pulse").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1900), RepeatMode.Reverse), label = "voice wave",
        )
        animated
    } else 0f
    Canvas(modifier) {
        if (presence <= 0.001f) return@Canvas
        val height = size.height * (0.18f + 0.26f * presence + 0.035f * pulse * presence)
        drawRect(
            Brush.verticalGradient(
                listOf(Color.Transparent, Color(0xFF075C2C).copy(alpha = 0.15f * presence),
                    alienGreen.copy(alpha = (0.22f + 0.11f * pulse) * presence)),
                startY = size.height - height, endY = size.height,
            ),
        )
        drawCircle(
            Brush.radialGradient(listOf(Color(0xFF52FFB2).copy(alpha = 0.12f * presence), Color.Transparent),
                center = Offset(size.width * (0.42f + 0.16f * pulse), size.height * 1.02f),
                radius = size.width * (0.82f + 0.08f * pulse)),
            center = Offset(size.width * (0.42f + 0.16f * pulse), size.height * 1.02f),
            radius = size.width * (0.82f + 0.08f * pulse),
        )
    }
}

@Composable
private fun LearnerCard(exchange: Exchange, font: FontFamily) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("ВЫ", color = muted, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        val ranges = exchange.answer?.corrections?.mapNotNull { findCorrectionRange(exchange.user, it.original) }.orEmpty()
        Surface(modifier = Modifier.fillMaxWidth(0.86f), shape = RoundedCornerShape(21.dp, 21.dp, 6.dp, 21.dp),
            color = panelRaised, border = androidx.compose.foundation.BorderStroke(1.dp, line.copy(alpha = 0.6f))) {
            val styled = buildAnnotatedString {
                append(exchange.user)
                ranges.forEach { range ->
                    addStyle(SpanStyle(color = mistakeRed, textDecoration = TextDecoration.LineThrough,
                        fontWeight = FontWeight.Bold), range.first, range.last + 1)
                }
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
        Surface(modifier = Modifier.fillMaxWidth(0.90f), shape = RoundedCornerShape(21.dp, 21.dp, 21.dp, 6.dp),
            color = panel, border = androidx.compose.foundation.BorderStroke(1.dp, line.copy(alpha = 0.35f))) {
            Text(reply, Modifier.padding(16.dp), color = ink, fontFamily = font,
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
            AlienMark(Modifier.size(36.dp))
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
                    textDecoration = TextDecoration.LineThrough, style = MaterialTheme.typography.bodyLarge)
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
    phase: VoicePhase,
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
            .border(1.dp, alienGreen.copy(alpha = 0.12f), inputShape)) {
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
            GlassButton(if (phase == VoicePhase.Thinking) "Думаю…" else "Отправить", font, onSubmit,
                enabled = ready && !busy && !listening && draft.isNotBlank(), primary = true,
                modifier = Modifier.weight(1f))
            GlassButton(if (listening) "Готово" else "Говорить", font, onSpeak,
                enabled = listening || (ready && !busy && phase == VoicePhase.Idle), primary = false,
                modifier = Modifier.weight(1f))
        }
        val hint = when (phase) {
            VoicePhase.Listening -> "Слушаю тебя. Нажми «Готово», когда закончишь."
            VoicePhase.Transcribing -> "Перевожу речь в текст прямо на телефоне…"
            VoicePhase.Thinking -> "Проверяю фразу и подбираю ответ…"
            VoicePhase.Speaking -> "Собеседник отвечает вслух…"
            VoicePhase.Idle -> "После ответа покажу ошибки и продолжу разговор."
        }
        Text(hint, color = muted, fontFamily = font, fontSize = 11.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally))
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
    val source = LocalGlassLight.current
    var exposure by remember { mutableFloatStateOf(0f) }
    val far = if (primary) Color(0xFF07170B) else Color(0xFF050F08)
    val near = if (primary) Color(0xFF1B3B20) else Color(0xFF102514)
    val fill = Brush.horizontalGradient(
        0f to lerp(far, near, 0.48f + 0.42f * exposure),
        0.08f to lerp(far, near, 0.30f + 0.28f * exposure),
        0.25f to far,
        1f to far,
    )
    val edge = alienGreen.copy(alpha = if (primary) 0.09f + 0.34f * exposure else 0.06f + 0.21f * exposure)
    Box(modifier.heightIn(min = 54.dp)
        .shadow(if (primary) 19.dp else 13.dp, shape,
            ambientColor = alienGreen.copy(alpha = (if (primary) 0.12f else 0.06f) + 0.20f * exposure),
            spotColor = alienGreen.copy(alpha = (if (primary) 0.10f else 0.04f) + 0.18f * exposure))
        .alpha(if (enabled) 1f else 0.54f)
        .onGloballyPositioned { coordinates ->
            if (source != Offset.Zero) {
                val origin = coordinates.positionInRoot()
                val nearest = Offset(source.x.coerceIn(origin.x, origin.x + coordinates.size.width),
                    source.y.coerceIn(origin.y, origin.y + coordinates.size.height))
                val distance = hypot(source.x - nearest.x, source.y - nearest.y)
                exposure = 1f / (1f + distance / (coordinates.size.height * 2.5f))
            }
        }
        .clip(shape).background(fill)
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
        val strength = 0.22f / (1f + distance / (size.height * 2.5f))
        val radius = size.width * 0.05f
        drawCircle(
            Brush.radialGradient(listOf(Color.White.copy(alpha = strength), Color.Transparent),
                center = nearest, radius = radius),
            radius = radius, center = nearest,
        )
    }
}
