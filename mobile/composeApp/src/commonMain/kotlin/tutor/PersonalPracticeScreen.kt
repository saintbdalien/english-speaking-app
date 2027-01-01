package tutor

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.withTransform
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
import tutor.domain.PersonalAnswer
import tutor.domain.PersonalSpeech
import tutor.domain.PersonalTutor
import tutor.domain.findCorrectionRange
import tutor.strings.Res
import tutor.strings.manrope
import tutor.strings.unbounded
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.delay

private val muted = Color(0xFFCFC8F5)
private val canvas = Color(0xFF0E0830)
private val alienGreen = Color(0xFFC8FF5E)
private val panel = Color(0xFF1E154C)
private val raised = Color(0xFF2C2169)
private val violet = Color(0xFF5136D6)
private val mistakeRed = Color(0xFFFF8A98)

@Composable
internal fun PersonalPracticeScreen(tutor: PersonalTutor, speech: PersonalSpeech, foreground: Boolean,
    initialCorrections: Boolean, onCorrectionsChanged: (Boolean) -> Unit) {
    val font = FontFamily(Font(Res.font.manrope))
    var ready by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tutor) {
        try {
            if (tutor.canResumePreparation() && !ready && error == null) preparing = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Не удалось проверить файлы. Попробуй ещё раз."
        }
    }
    LaunchedEffect(preparing) {
        if (!preparing) return@LaunchedEffect
        val monitor = launch {
            while (true) {
                try { progress = tutor.downloadProgress() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { break }
                delay(500)
            }
        }
        try {
            ready = tutor.prepare()
            if (!ready) error = "Не удалось подготовить разговор."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Не удалось подготовить разговор. Проверь сеть и свободное место."
        } finally {
            monitor.cancel()
            preparing = false
        }
    }
    Surface(Modifier.fillMaxSize(), color = canvas, contentColor = Color.White) {
        if (!opened) {
            WelcomeScene(font, preparing, progress, ready, error) {
                if (ready) opened = true else {
                    error = null
                    preparing = true
                }
            }
        } else {
            val scope = rememberCoroutineScope()
            val chat = remember(tutor, speech) { Conversation(scope, tutor, speech, initialCorrections, onCorrectionsChanged) }
            DisposableEffect(chat) { onDispose { chat.cancel() } }
            LaunchedEffect(foreground) {
                if (!foreground) chat.background()
            }
            LaunchedEffect(chat.call, chat.muted, chat.phase, foreground) {
                if (foreground && chat.call && !chat.muted && chat.idle) chat.record()
            }
            ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(fontFamily = font, fontSize = 17.sp,
                lineHeight = 24.sp, color = Color.White)) { Chat(chat) }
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
private fun AlienMark(modifier: Modifier = Modifier, tile: Boolean = true, phase: Phase = Phase.Idle) {
    val blink = if (!tile) rememberInfiniteTransition(label = "eyes").animateFloat(1f, 1f,
        infiniteRepeatable(androidx.compose.animation.core.keyframes {
            durationMillis = 4600
            1f at 4300
            0.08f at 4410
            1f at 4530
        }), label = "blink").value else 1f
    val open = if (phase == Phase.Speaking) rememberInfiniteTransition(label = "face").animateFloat(
        0.35f, 1f, infiniteRepeatable(tween(190), RepeatMode.Reverse), label = "mouth").value else 1f
    Canvas(modifier) {
        val markScale = size.width / (if (tile) 512f else 420f)
        withTransform({ scale(markScale, markScale, pivot = Offset.Zero)
            if (!tile) translate(-46f, -56f) }) {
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
            if (tile) drawRoundRect(Brush.radialGradient(listOf(Color(0xFF7457FF), Color(0xFF2A119E)),
                center = Offset(256f, 205f), radius = 384f),
                size = Size(512f, 512f), cornerRadius = CornerRadius(116f))
            if (tile) withTransform({ translate(top = 16f) }) { drawPath(bubble, Color(0xFF14055C).copy(alpha = 0.45f)) }
            drawPath(bubble, Brush.radialGradient(colorStops = arrayOf(
                0f to Color(0xFFEDFF9E), 0.55f to Color(0xFFC8FF5E), 1f to Color(0xFF79D62E)),
                center = Offset(195f, 143f), radius = 410f))
            val thinking = phase == Phase.Thinking || phase == Phase.Reviewing || phase == Phase.Transcribing
            withTransform({
                if (thinking) translate(10f, -18f)
                scale(1f, blink, Offset(256f, 228f))
            }) {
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
            }
            if (thinking || phase == Phase.Listening) {
                val smile = Path().apply {
                    if (thinking) { moveTo(236f, 340f); quadraticTo(262f, 352f, 290f, 332f) }
                    else { moveTo(212f, 326f); quadraticTo(256f, 366f, 300f, 326f) }
                }
                drawPath(smile, eye, style = Stroke(16f, cap = StrokeCap.Round))
            } else {
                withTransform({ if (phase == Phase.Speaking) scale(1f, open, Offset(256f, 312f)) }) {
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
    }
}

@Composable
private fun WelcomeScene(font: FontFamily, preparing: Boolean, progress: Float, ready: Boolean, error: String?, onPrepare: () -> Unit) {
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
                    Box(Modifier.fillMaxWidth().height(60.dp).clip(RoundedCornerShape(30.dp))
                        .background(raised).progressSemantics(progress), contentAlignment = Alignment.Center) {
                        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(progress).background(violet))
                        val tenths = (progress * 13).toInt()
                        Text(if (progress >= 1f) "Подготовка разговора…" else "${tenths / 10},${tenths % 10} из 1,3 ГБ",
                            fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                } else {
                    if (error != null) Text(error, color = mistakeRed, fontFamily = font, textAlign = TextAlign.Center)
                    Button(onClick = onPrepare, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                        shape = RoundedCornerShape(30.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = alienGreen, contentColor = purple)) {
                        Text(if (ready) "Поболтаем?" else if (error == null) "Начать" else "Попробовать снова", color = purple,
                            fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                }
                Text(if (ready) "Всё готово" else if (preparing) "Дальше интернет не понадобится"
                    else "Скачаем до 1,3 ГБ · лучше по Wi-Fi",
                    color = Color(0xFFB3AAE0), fontFamily = font, fontSize = 14.sp,
                    lineHeight = 20.sp, textAlign = TextAlign.Center)
            }
        }
    }
}

private enum class Symbol(val data: String) {
    Edit("M4 20h4L19 9l-4-4L4 16v4M13 7l4 4"),
    Mic("M9 5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0ZM5 11a7 7 0 0 0 14 0M12 18v4"),
    Wave("M4 10v4M8 6v12M12 3v18M16 7v10M20 10v4"),
    Send("M12 19V5M6 11l6-6 6 6"),
    End("M2.5 14.5c5.5-5.5 13.5-5.5 19 0L19 17.5l-4-1.5v-2.8c-2-.6-4-.6-6 0V16l-4 1.5Z"),
    Sound("M4 10v4h4l5 4V6L8 10H4M16.5 9a4 4 0 0 1 0 6M19 6.5a8 8 0 0 1 0 11"),
    Mini("M20 4l-6 6M14 5v5h5M4 20l6-6M10 19v-5H5"),
    Translate("M4 6h9M8.5 4v2M11 6c-1 4-4 7-7 8M6 9c1 2 4 4 6 5M12 20l4-9 4 9M13.5 17h5"),
    Hint("M9 18h6M10 21h4M12 3a6 6 0 0 0-4 10.5c.7.7 1 1.5 1 1.5h6s.3-.8 1-1.5A6 6 0 0 0 12 3Z")
}

@Composable
private fun Glyph(icon: Symbol, color: Color = Color.White, off: Boolean = false) {
    val path = remember(icon) { PathParser().parsePathString(icon.data).toPath() }
    Canvas(Modifier.size(24.dp)) {
        withTransform({ scale(size.width / 24f, size.height / 24f, Offset.Zero) }) {
            drawPath(path, color, style = Stroke(2f, cap = StrokeCap.Round))
            if (off) drawLine(color, Offset(3f, 3f), Offset(21f, 21f), 2f)
        }
    }
}

@Composable
private fun Action(icon: Symbol, label: String, bg: Color = Color.Transparent, off: Boolean = false,
    large: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val light = bg == Color.White || bg == alienGreen
    Box(Modifier.size(if (large) 64.dp else 48.dp).clip(RoundedCornerShape(50))
        .background(bg).semantics { contentDescription = label }
        .clickable(enabled = enabled, role = Role.Button, onClick = click), contentAlignment = Alignment.Center) {
        Glyph(icon, if (light) canvas else Color.White, off)
    }
}

@Composable
private fun Link(icon: Symbol, label: String, enabled: Boolean, click: () -> Unit) {
    Row(Modifier.heightIn(min = 46.dp).clip(RoundedCornerShape(18.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = click).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Glyph(icon, muted)
        Text(label, color = muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Chat(c: Conversation) {
    if (c.hintsOpen) HintDialog(c)
    c.summary?.let { summary ->
        SummaryDialog(summary) { c.summary = null }
    }
    BackHandler(enabled = c.call || c.recording) {
        if (c.call && c.mini) c.hangup() else if (c.call) c.mini = true else c.cancel()
    }
    if (c.call && !c.mini) {
        CallScreen(c)
        return
    }
    val scroll = rememberScrollState()
    LaunchedEffect(c.messages.size, c.messages.lastOrNull(), c.translated, scroll.maxValue) {
        scroll.animateScrollTo(scroll.maxValue)
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.safeDrawingPadding().widthIn(max = 600.dp).fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)) {
            if (c.call) CallBar(c) else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AlienMark(Modifier.size(42.dp))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text("English Speaking", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("Работает без интернета", color = alienGreen, fontSize = 13.sp)
                }
                Text(if (c.mixedLanguage) "EN + RU" else "EN",
                    color = alienGreen, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(24.dp)).background(raised)
                        .clickable(enabled = c.idle, role = Role.Button,
                            onClickLabel = if (c.mixedLanguage) "Диктовать на английском" else "Включить русский и английский"
                        ) { c.mixedLanguage = !c.mixedLanguage }
                        .padding(horizontal = 12.dp, vertical = 14.dp))
                if (c.messages.any { it.user.isNotBlank() }) {
                    TextButton(onClick = { c.summary = summarize(c.messages) }, enabled = c.idle) {
                        Text("Итоги", color = muted, fontSize = 14.sp)
                    }
                }
                Action(Symbol.Edit, "Новый разговор", click = c::reset)
            }
            CorrectionSwitch(c)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (c.messages.isEmpty()) Topics(c)
                else Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(6.dp, 18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    c.messages.forEachIndexed { index, m ->
                        if (m.duration != null) {
                            Text("Голосовой разговор, ${m.duration}", Modifier.align(Alignment.CenterHorizontally),
                                fontSize = 14.sp, color = muted)
                        } else {
                            if (m.user.isNotEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                Text(m.user, Modifier.widthIn(max = 310.dp)
                                    .background(violet, RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)).padding(16.dp, 11.dp))
                            }
                            Corrections(m)
                            m.answer?.let { answer ->
                                Reveal {
                                    Column {
                                        Text(answer.reply)
                                        if (c.translated == index) Text(m.translation.orEmpty(),
                                            Modifier.padding(top = 8.dp), color = muted)
                                        Row {
                                            Link(Symbol.Sound, if (c.playing == index) "Стоп" else "Слушать",
                                                c.idle || c.playing == index) { c.replay(index) }
                                            Link(Symbol.Translate, if (c.translated == index) "Скрыть перевод" else "Перевести",
                                                c.idle || m.translation != null) { c.toggleTranslation(index) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!c.idle && !c.recording && c.phase != Phase.Speaking) Text(c.phase.label + "…", color = muted)
                }
            }
            if (!c.hintsOpen) c.error?.let { Text(it, color = mistakeRed, fontSize = 14.sp, lineHeight = 19.sp) }
            Composer(c)
        }
    }
}

@Composable
private fun CorrectionSwitch(c: Conversation) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .toggleable(value = c.correctionsEnabled, role = Role.Switch, onValueChange = c::setCorrections)
        .padding(horizontal = 10.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Исправлять ошибки", Modifier.weight(1f), color = muted, fontSize = 15.sp)
        Switch(checked = c.correctionsEnabled, onCheckedChange = null,
            colors = SwitchDefaults.colors(checkedTrackColor = alienGreen, checkedThumbColor = canvas,
                uncheckedTrackColor = raised, uncheckedThumbColor = muted))
    }
}

@Composable
private fun Corrections(m: Message) {
    m.corrections.forEach { fix ->
        val range = findCorrectionRange(m.user, fix.original) ?: return@forEach
        Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(20.dp)).padding(16.dp)) {
            Text(buildAnnotatedString {
                append(m.user.substring(0, range.first))
                pushStyle(SpanStyle(color = mistakeRed, textDecoration = TextDecoration.LineThrough))
                append(m.user.substring(range))
                pop()
                pushStyle(SpanStyle(color = alienGreen, fontWeight = FontWeight.Bold))
                append(" " + fix.corrected)
                pop()
                append(m.user.substring(range.last + 1))
            })
            Text(fix.explanation, Modifier.padding(top = 6.dp), color = muted, fontSize = 14.sp)
        }
    }
}

@Composable
private fun Topics(c: Conversation) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        AlienMark(Modifier.size(132.dp), tile = false)
        Text("О чём поболтаем?", fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        @Composable fun topic(title: String, question: String, translation: String, suggestion: String) {
            Text(title, Modifier.clip(RoundedCornerShape(24.dp)).background(panel)
                .clickable(enabled = c.idle && !c.call, role = Role.Button) {
                    c.messages.add(Message(answer = PersonalAnswer(question, emptyList()),
                        translation = translation, suggestion = suggestion))
                }.padding(16.dp, 12.dp), fontSize = 15.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            topic("Фильмы", "What is the best film you have seen this year?",
                "Какой лучший фильм ты видел в этом году?", "I saw a great comedy.")
            topic("Путешествия", "Where would you like to travel next?",
                "Куда бы ты хотел поехать дальше?", "I'd like to go somewhere warm.")
        }
        topic("Планы на выходные", "What are you doing this weekend?",
            "Что ты делаешь в эти выходные?", "I'm meeting some friends this weekend.")
    }
}

@Composable
private fun Composer(c: Conversation) {
    val focus = LocalFocusManager.current
    if (c.recording && !c.call) {
        Text(c.caption.ifBlank { "Говорите…" }, Modifier.fillMaxWidth().heightIn(max = 112.dp).verticalScroll(rememberScrollState()).background(raised, RoundedCornerShape(24.dp)).padding(16.dp))
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(32.dp)).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(" ● ", color = mistakeRed)
            Text(clock(c.elapsed))
            Text("Отмена", Modifier.weight(1f).clickable(onClick = c::cancel).padding(vertical = 12.dp),
                color = muted, textAlign = TextAlign.Center)
            Action(Symbol.Edit, "Исправить текст перед отправкой") { c.finish(false) }
            Action(Symbol.Send, "Отправить", alienGreen) { c.finish(true) }
        }
        return
    }
    if (c.idle && !c.call) {
        Link(Symbol.Hint, if (c.lastReply == null) "Как сказать по-английски?" else "Подсказка", true, c::openHints)
    }
    Row(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(30.dp)).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(c.draft, c::edit, Modifier.weight(1f).padding(horizontal = 10.dp),
            enabled = c.idle || (c.call && c.recording), maxLines = 5, cursorBrush = SolidColor(alienGreen),
            textStyle = LocalTextStyle.current.copy(color = Color.White, fontSize = 16.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { c.send() }),
            decorationBox = { field ->
                Box {
                    if (c.draft.isEmpty()) Text(if (c.call && c.recording) "Напишите по-английски" else if (!c.idle) c.phase.label + "…"
                        else "Напишите по-английски", color = muted, fontSize = 15.sp)
                    field()
                }
            })
        if (c.showStop) Action(Symbol.End, "Остановить", raised, click = c::cancel)
        else if (c.draft.isNotBlank()) Action(Symbol.Send, "Отправить", alienGreen, enabled = c.idle, click = c::send)
        else if (c.call) Action(Symbol.Wave, "Развернуть разговор", alienGreen) { c.mini = false }
        else if (c.idle) {
            Action(Symbol.Mic, "Надиктовать сообщение") { focus.clearFocus(); c.record() }
            Action(Symbol.Wave, "Начать голосовой разговор", alienGreen) { focus.clearFocus(); c.beginCall() }
        }
    }
}

private val Conversation.status get() = if (muted && idle) "Микрофон выключен" else phase.label

@Composable
private fun CallBar(c: Conversation) {
    Row(Modifier.fillMaxWidth().background(raised, RoundedCornerShape(36.dp)).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable { c.mini = false }, verticalAlignment = Alignment.CenterVertically) {
            AlienMark(Modifier.size(44.dp), false, c.phase)
            Column(Modifier.padding(start = 8.dp)) {
                Text(c.status, fontSize = 15.sp)
                Text(clock(c.elapsed), color = muted, fontSize = 14.sp)
            }
        }
        Action(Symbol.Mic, if (c.muted) "Включить микрофон" else "Выключить микрофон",
            if (c.muted) Color.White else panel, c.muted, click = c::toggleMic)
        Spacer(Modifier.width(6.dp))
        Action(Symbol.End, "Завершить разговор", Color(0xFFE43554), click = c::hangup)
    }
}

@Composable
private fun CallScreen(c: Conversation) {
    val pulse by rememberInfiniteTransition(label = "aura").animateFloat(0.82f, 1f,
        infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "breath")
    val intensity by animateFloatAsState(when {
        c.muted -> 0.1f
        c.phase == Phase.Speaking -> 1f
        c.recording -> 0.55f
        else -> 0.3f
    }, tween(400), label = "phase")
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(listOf(Color(0xFF4328B8).copy(alpha = intensity * pulse), Color.Transparent),
                Offset(size.width / 2, size.height), size.width * 1.15f))
        }
        Column(Modifier.safeDrawingPadding().widthIn(max = 540.dp).fillMaxSize().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(clock(c.elapsed), fontWeight = FontWeight.Bold)
                Box(Modifier.align(Alignment.CenterEnd)) {
                    Action(Symbol.Hint, "Подсказка", enabled = c.idle || c.recording, click = c::openHints)
                }
                Box(Modifier.align(Alignment.CenterStart)) {
                    Action(Symbol.Mini, "Свернуть разговор") { c.mini = true }
                }
            }
            CorrectionSwitch(c)
            val reviewed = c.messages.lastOrNull()?.takeIf {
                it.corrections.isNotEmpty() && (c.phase == Phase.Thinking || c.phase == Phase.Speaking)
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(if (reviewed == null) 280.dp else 120.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(Brush.radialGradient(listOf(alienGreen.copy(alpha = intensity * pulse * 0.7f),
                            Color.Transparent), center, size.minDimension / 2))
                    }
                    AlienMark(Modifier.size(164.dp).graphicsLayer { translationY = 12.dp.toPx() * (pulse - 1f) }
                        .clickable(enabled = c.phase == Phase.Speaking || c.recording,
                            onClickLabel = if (c.recording) "Закончить фразу" else "Перебить") {
                            if (c.recording) c.finish(true) else c.cancel()
                        }, false, c.phase)
                }
                Text(c.status, color = alienGreen, fontWeight = FontWeight.Bold)
                if (reviewed != null) Corrections(reviewed)
                if (reviewed == null || c.phase == Phase.Speaking) Text(c.caption, Modifier.padding(12.dp), fontSize = 23.sp, lineHeight = 31.sp,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                if (c.phase == Phase.Speaking) Text("Нажмите на маскота, чтобы перебить",
                    textAlign = TextAlign.Center, color = muted, fontSize = 14.sp)
                if (!c.hintsOpen) c.error?.let { Text(it, color = mistakeRed, textAlign = TextAlign.Center) }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                @Composable fun control(icon: Symbol, label: String, on: Boolean, click: () -> Unit) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        val bg = when {
                            icon == Symbol.End -> Color(0xFFE43554)
                            icon == Symbol.Sound && on || icon == Symbol.Mic && !on -> Color.White
                            else -> Color.White.copy(alpha = 0.16f)
                        }
                        Action(icon, label, bg, !on, true, click = click)
                        Text(label, Modifier.padding(top = 8.dp), fontSize = 13.sp, textAlign = TextAlign.Center)
                    }
                }
                control(Symbol.Sound, "Динамик", c.speaker, c::toggleSpeaker)
                control(Symbol.End, "Завершить", true, c::hangup)
                control(Symbol.Mic, "Микрофон", !c.muted, c::toggleMic)
            }
        }
    }
}

@Composable
private fun HintDialog(c: Conversation) {
    var word by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(HintLevel.Word) }
    AlertDialog(
        onDismissRequest = c::closeHints, containerColor = panel,
        titleContentColor = Color.White, textContentColor = muted,
        title = { Text("Нужна подсказка?", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (c.call) Text("Микрофон на паузе")
                if (c.lastReply != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        HintLevel.entries.forEach { level ->
                            TextButton(enabled = c.idle, onClick = {
                                selected = level
                                c.hint(level, word)
                            }, contentPadding = PaddingValues(4.dp)) {
                                Text(level.label, color = if (selected == level) alienGreen else muted)
                            }
                        }
                    }
                }
                if (selected == HintLevel.Word) {
                    OutlinedTextField(word, { word = it.take(60); c.clearHint() }, Modifier.fillMaxWidth(),
                        singleLine = true, enabled = c.idle, label = { Text("Слово по-русски") },
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White, focusedBorderColor = alienGreen,
                            focusedLabelColor = alienGreen, unfocusedLabelColor = muted, cursorColor = alienGreen))
                    if (word.isNotBlank()) TextButton(onClick = { c.hint(HintLevel.Word, word) }, enabled = c.idle) {
                        Text("Перевести", color = alienGreen)
                    } else if (c.hintText.isEmpty() && c.idle) {
                        Text("В режиме EN + RU можно спросить вслух «Как будет выставка?»")
                    }
                }
                if (!c.idle) Text("Подбираю подсказку…")
                c.error?.let { Text(it, color = mistakeRed) }
                if (c.hintText.isNotEmpty()) Text(c.hintText, color = alienGreen, fontSize = 22.sp,
                    lineHeight = 28.sp, fontWeight = FontWeight.Bold)
            }
        },
        confirmButton = {
            if (!c.call && c.hintText.isNotEmpty()) TextButton(onClick = c::insertHint) {
                Text("Вставить", color = alienGreen)
            }
        },
        dismissButton = { TextButton(onClick = c::closeHints) {
            Text(if (c.call) "К разговору" else "Закрыть", color = muted)
        } },
    )
}

@Composable
private fun SummaryDialog(summary: PracticeSummary, close: () -> Unit) {
    var index by remember(summary) { mutableIntStateOf(-1) }
    val card = summary.cards.getOrNull(index)
    var input by remember(index) { mutableStateOf("") }
    var revealed by remember(index) { mutableStateOf(false) }
    var correct by remember(summary) { mutableIntStateOf(0) }
    AlertDialog(
        onDismissRequest = close, containerColor = panel, titleContentColor = Color.White, textContentColor = muted,
        title = {
            Text(when {
                index < 0 -> "Итоги разговора"
                card != null -> "Повторение · ${index + 1} из ${summary.cards.size}"
                else -> "Практика завершена"
            }, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    index < 0 -> {
                        summary.duration?.let { Text("Время звонка · $it") }
                        Text("Английских слов · ${summary.words}", color = alienGreen,
                            fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        Text("Твоих реплик · ${summary.turns}")
                        Text(if (summary.cards.isEmpty()) "В этом разговоре нет исправлений для повтора."
                            else "Для повторения · ${summary.cards.size}")
                        summary.cards.forEach {
                            Text(buildAnnotatedString {
                                pushStyle(SpanStyle(color = mistakeRed, textDecoration = TextDecoration.LineThrough))
                                append(it.fix.original)
                                pop()
                                pushStyle(SpanStyle(color = alienGreen))
                                append("  →  " + it.fix.corrected)
                            })
                        }
                    }
                    card != null -> {
                        Text("Заполни пропуск в своей фразе")
                        Text(card.prompt, color = Color.White, fontSize = 19.sp)
                        if (!revealed) {
                            OutlinedTextField(input, { input = it.take(200) }, Modifier.fillMaxWidth(),
                                label = { Text("Твой вариант") },
                                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White, focusedBorderColor = alienGreen,
                                    focusedLabelColor = alienGreen, unfocusedLabelColor = muted, cursorColor = alienGreen))
                        } else {
                            Text(if (card.accepts(input)) "Верно!" else "Вариант собеседника", color = muted)
                            Text(card.fix.corrected, color = alienGreen, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text(card.fix.explanation)
                        }
                    }
                    else -> Text("Совпало с подсказкой · $correct из ${summary.cards.size}", color = alienGreen)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                when {
                    summary.cards.isEmpty() || index == summary.cards.size -> close()
                    index < 0 || revealed -> index++
                    else -> {
                        if (card?.accepts(input) == true) correct++
                        revealed = true
                    }
                }
            }, colors = ButtonDefaults.buttonColors(containerColor = alienGreen, contentColor = canvas)) {
                Text(when {
                    summary.cards.isEmpty() || index == summary.cards.size -> "Готово"
                    index < 0 -> "Закрепить"
                    revealed -> "Дальше"
                    input.isBlank() -> "Показать ответ"
                    else -> "Проверить"
                })
            }
        },
        dismissButton = {
            if (summary.cards.isNotEmpty() && index < summary.cards.size) {
                TextButton(onClick = close) { Text("В чат", color = muted) }
            }
        },
    )
}
