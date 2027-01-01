package tutor

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import tutor.domain.*
import kotlin.time.TimeSource

internal enum class Phase(val label: String) {
    Idle("Слушаю"), Listening("Слушаю"), Transcribing("Распознаю"), Reviewing("Проверяю фразу"), Thinking("Думаю"),
    Speaking("Говорю"), Translating("Перевожу"), Suggesting("Подбираю ответ")
}

internal data class Message(
    val user: String = "",
    val answer: PersonalAnswer? = null,
    val translation: String? = null,
    val suggestion: String? = null,
    val duration: String? = null,
    val corrections: List<PersonalCorrection> = answer?.corrections.orEmpty(),
)

internal fun clock(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

/** One active operation owns the microphone, model or playback at a time. */
internal class Conversation(
    private val scope: CoroutineScope,
    private val tutor: PersonalTutor,
    private val speech: PersonalSpeech,
    initialCorrections: Boolean = true,
    private val onCorrectionsChanged: (Boolean) -> Unit = {},
) {
    val messages = mutableStateListOf<Message>()
    var draft by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var phase by mutableStateOf(Phase.Idle)
        private set
    var playing by mutableIntStateOf(-1)
    var translated by mutableIntStateOf(-1)
    var call by mutableStateOf(false)
    var mini by mutableStateOf(false)
    var mixedLanguage by mutableStateOf(false)
    var muted by mutableStateOf(false)
    var speaker by mutableStateOf(true)
    var elapsed by mutableIntStateOf(0)
    var caption by mutableStateOf("")
    var hintsOpen by mutableStateOf(false)
        private set
    var hintText by mutableStateOf("")
        private set
    var summary by mutableStateOf<PracticeSummary?>(null)
    private var resumeMic = false
    private var callStart = 0
    private var sendRecording = false
    var correctionsEnabled by mutableStateOf(initialCorrections)
        private set
    private var correctionAudio: Job? = null

    fun setCorrections(enabled: Boolean) {
        correctionsEnabled = enabled
        if (!enabled) correctionAudio?.cancel()
        onCorrectionsChanged(enabled)
    }

    private var operation: Job? = null
    private var timer: Job? = null
    val idle get() = phase == Phase.Idle
    val showStop get() = !call && !idle && !recording
    val recording get() = phase == Phase.Listening
    val lastReply get() = messages.lastOrNull { it.answer != null }?.answer?.reply

    fun edit(value: String) {
        if (call && recording && value.isNotBlank()) toggleMic()
        draft = value.take(500)
    }

    private fun startTimer() {
        elapsed = 0
        val start = TimeSource.Monotonic.markNow()
        timer?.cancel()
        timer = scope.launch {
            while (isActive) {
                delay(500)
                elapsed = start.elapsedNow().inWholeSeconds.toInt()
            }
        }
    }

    private fun launch(initial: Phase, block: suspend () -> Unit) {
        if (!idle) return
        phase = initial
        error = null
        operation = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                error = when (phase) {
                    Phase.Listening, Phase.Transcribing -> "Не расслышал фразу. Попробуй сказать ещё раз."
                    Phase.Translating -> "Не удалось перевести. Попробуй ещё раз."
                    Phase.Suggesting -> "Не удалось подобрать ответ."
                    Phase.Speaking -> "Проверь английский голос в настройках синтеза речи Android."
                    else -> "Не удалось получить ответ. Попробуй ещё раз."
                }
                if (call) muted = true
            } finally {
                if (isActive) {
                    playing = -1
                    phase = Phase.Idle
                }
            }
        }
    }

    fun background() {
        if (call) hangup() else {
            cancel()
            closeHints()
        }
    }

    private fun recoverText(text: String) {
        val combined = listOf(draft.trimEnd(), text).filter(String::isNotEmpty).joinToString(" ")
        draft = combined.take(500)
        if (call) {
            muted = true
            mini = true
        }
        if (combined.length > 500) error = "Сохранены первые 500 символов. Проверь текст."
    }

    fun cancel() {
        if (!call && (phase == Phase.Thinking || phase == Phase.Reviewing)) {
            val pending = messages.lastOrNull()
            if (pending != null && pending.answer == null && pending.user.isNotBlank()) {
                messages.removeAt(messages.lastIndex)
                recoverText(pending.user)
            }
        }
        operation?.cancel()
        speech.stop()
        if (!call) timer?.cancel()
        playing = -1
        phase = Phase.Idle
    }

    fun reset() {
        cancel()
        summary = null
        closeHints()
        messages.clear()
        translated = -1
        draft = ""
        error = null
    }

    fun toggleTranslation(index: Int) {
        val message = messages[index]
        if (translated == index) translated = -1
        else if (message.translation != null) translated = index
        else launch(Phase.Translating) {
            val result = tutor.translate(requireNotNull(message.answer).reply)
            currentCoroutineContext().ensureActive()
            messages[index] = messages[index].copy(translation = result)
            translated = index
        }
    }

    fun openHints() {
        if (hintsOpen || (!idle && !recording)) return
        resumeMic = call && !muted
        if (resumeMic) toggleMic()
        hintsOpen = true
        error = null
    }

    fun clearHint() {
        hintText = ""
        error = null
    }

    fun closeHints() {
        if (!hintsOpen) return
        clearHint()
        if (phase == Phase.Suggesting) cancel()
        hintsOpen = false
        if (call && resumeMic) muted = false
        resumeMic = false
    }

    fun insertHint() {
        if (hintText.isBlank()) return
        val combined = listOf(draft.trimEnd(), hintText).filter(String::isNotEmpty).joinToString(" ")
        if (combined.length > 500) {
            error = "Подсказка не помещается. Сократи сообщение."
            return
        }
        edit(combined)
        closeHints()
    }

    fun hint(level: HintLevel, russian: String = "") {
        if (!idle) return
        openHints()
        hintText = ""
        launch(Phase.Suggesting) {
            hintText = if (level == HintLevel.Word && russian.isNotBlank()) {
                tutor.lookup(russian.trim().take(60)).also { currentCoroutineContext().ensureActive() }
            } else {
                val index = messages.indexOfLast { it.answer != null }
                val message = messages.getOrNull(index) ?: return@launch
                val suggestion = message.suggestion ?: tutor.suggest(requireNotNull(message.answer).reply)
                currentCoroutineContext().ensureActive()
                messages[index] = messages[index].copy(suggestion = suggestion)
                level.reveal(suggestion)
            }
        }
    }

    private suspend fun play(index: Int) {
        phase = Phase.Speaking
        playing = index
        caption = requireNotNull(messages[index].answer).reply
        check(speech.speakEnglish(caption))
    }

    fun replay(index: Int) {
        if (playing == index) cancel() else launch(Phase.Speaking) { play(index) }
    }

    private suspend fun respond(text: String) {
        phase = Phase.Thinking
        caption = text
        val history = messages.mapNotNull { m -> m.answer?.let { PersonalTurn(m.user, it.reply) } }.takeLast(3)
        val index = messages.size
        messages.add(Message(user = text))
        val fixes = if (correctionsEnabled) {
            phase = Phase.Reviewing
            try {
                tutor.review(text).takeIf { correctionsEnabled }.orEmpty()
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                emptyList()
            }
        } else emptyList()
        currentCoroutineContext().ensureActive()
        messages[index] = Message(user = text, corrections = fixes)
        phase = Phase.Thinking
        val answer = try {
            coroutineScope {
                // Generate while the learner hears the correction, but never play both at once.
                if (call && speaker && fixes.isNotEmpty()) {
                    val corrected = fixes.mapNotNull { fix ->
                        findCorrectionRange(text, fix.original)?.let { it to fix.corrected }
                    }.sortedByDescending { it.first.first }.fold(text) { phrase, (range, replacement) ->
                        phrase.replaceRange(range, replacement)
                    }
                    correctionAudio = launch {
                        try {
                            speech.speakEnglish("Try saying: $corrected")
                        } catch (failure: Exception) {
                            ensureActive()
                        }
                    }
                }
                tutor.answer(text, history)
            }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            messages.removeAt(index)
            recoverText(text)
            throw failure
        } finally {
            correctionAudio = null
        }
        currentCoroutineContext().ensureActive()
        messages[index] = Message(text, answer.copy(corrections = fixes))
        caption = answer.reply
        if (!call || speaker) play(index)
    }

    fun send() {
        val text = draft.trim()
        if (text.isEmpty()) return
        launch(Phase.Thinking) {
            draft = ""
            respond(text)
        }
    }

    fun record() {
        if (!idle || muted) return
        sendRecording = call
        if (!call || speaker) caption = ""
        if (!call) startTimer()
        launch(Phase.Listening) {
            var partial = ""
            val text = try {
                speech.recognizeEnglish(call, mixedLanguage, {
                    if (it.isNotBlank()) partial = it
                    if (recording) caption = it
                }) {
                    phase = Phase.Transcribing
                    if (!call) timer?.cancel()
                }.also { check(it.isNotBlank()) }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (call) muted = true
                error = when {
                    failure is MicrophoneDenied -> "Разреши доступ к микрофону в настройках приложения."
                    partial.isNotBlank() -> {
                        recoverText(partial)
                        "Фраза могла оборваться. Проверь текст и нажми «Отправить»."
                    }
                    else -> "Не расслышал фразу. Попробуй ещё раз."
                }
                return@launch
            } finally {
                if (!call && currentCoroutineContext().isActive) timer?.cancel()
            }
            currentCoroutineContext().ensureActive()
            val word = requestedWord(text)
            if (word != null && sendRecording) {
                phase = Phase.Suggesting
                resumeMic = call && !muted
                if (call) muted = true
                hintsOpen = true
                hintText = tutor.lookup(word).also { currentCoroutineContext().ensureActive() }
            } else if (text.length > 500) {
                recoverText(text)
            } else if (sendRecording) respond(text) else draft = text
        }
    }

    fun finish(send: Boolean) {
        if (!recording) return
        sendRecording = send
        phase = Phase.Transcribing
        speech.stopListening()
    }

    fun beginCall() {
        if (!idle) return
        mini = false
        caption = ""
        muted = false
        speaker = true
        callStart = messages.size
        call = true
        startTimer()
    }

    fun toggleMic() {
        muted = !muted
        if (muted && (recording || phase == Phase.Transcribing)) {
            caption = ""
            cancel()
        }
    }

    fun toggleSpeaker() {
        speaker = !speaker
        if (!speaker) correctionAudio?.cancel()
        if (!speaker && phase == Phase.Speaking) cancel()
    }

    fun hangup() {
        if (!call) return
        error = null
        cancel()
        call = false
        timer?.cancel()
        muted = false
        mini = false
        closeHints()
        summary = summarize(messages.drop(callStart), clock(elapsed))
        messages.add(Message(duration = clock(elapsed)))
    }
}
