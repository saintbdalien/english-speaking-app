package tutor

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import tutor.domain.*
import kotlin.time.TimeSource

internal enum class Phase(val label: String) {
    Idle("Слушаю"), Listening("Слушаю"), Transcribing("Распознаю"), Thinking("Думаю"),
    Speaking("Говорю"), Translating("Перевожу"), Suggesting("Подбираю ответ")
}

internal data class Message(
    val user: String = "",
    val answer: PersonalAnswer? = null,
    val translation: String? = null,
    val suggestion: String? = null,
    val duration: String? = null,
)

internal fun clock(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

/** One active operation owns the microphone, model or playback at a time. */
internal class Conversation(
    private val scope: CoroutineScope,
    private val tutor: PersonalTutor,
    private val speech: PersonalSpeech,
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
    private var sendRecording = false
    private var operation: Job? = null
    private var timer: Job? = null
    val idle get() = phase == Phase.Idle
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
                    Phase.Listening, Phase.Transcribing -> "Не удалось распознать речь. Проверь доступ к микрофону и попробуй ещё раз."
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

    fun cancel() {
        operation?.cancel()
        speech.stop()
        if (!call) timer?.cancel()
        playing = -1
        phase = Phase.Idle
    }

    fun reset() {
        cancel()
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
            messages[index] = message.copy(translation = result)
            translated = index
        }
    }

    fun hint() {
        val message = messages.lastOrNull { it.answer != null } ?: return
        val reply = message.answer?.reply ?: return
        launch(Phase.Suggesting) {
            val suggestion = message.suggestion ?: tutor.suggest(reply)
            currentCoroutineContext().ensureActive()
            draft = suggestion.take(500)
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
        val answer = try {
            tutor.answer(text, history)
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            messages.removeAt(index)
            draft = text
            throw failure
        }
        currentCoroutineContext().ensureActive()
        messages[index] = Message(text, answer)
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
            val text = try {
                speech.recognizeEnglish(call, mixedLanguage, { if (recording) caption = it }) {
                    phase = Phase.Transcribing
                    if (!call) timer?.cancel()
                }
            } finally {
                if (!call && currentCoroutineContext().isActive) timer?.cancel()
            }
            currentCoroutineContext().ensureActive()
            if (text.length > 500) {
                draft = text.take(500)
                error = "Фраза слишком длинная. Проверь текст перед отправкой."
                if (call) muted = true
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
        muted = false
        speaker = true
        call = true
        startTimer()
    }

    fun toggleMic() {
        muted = !muted
        if (muted && recording) {
            caption = ""
            cancel()
        }
    }

    fun toggleSpeaker() {
        speaker = !speaker
        if (!speaker && phase == Phase.Speaking) cancel()
    }

    fun hangup() {
        if (!call) return
        error = null
        call = false
        muted = false
        mini = false
        cancel()
        messages.add(Message(duration = clock(elapsed)))
    }
}
