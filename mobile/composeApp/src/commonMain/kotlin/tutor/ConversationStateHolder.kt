package tutor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlin.random.Random
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tutor.domain.AppError
import tutor.domain.ConversationRepository
import tutor.domain.Outcome
import tutor.domain.SubmitTurnUseCase
import tutor.model.LocalMediaRef
import tutor.model.Turn
import tutor.model.TurnInput
import tutor.model.TurnStatus
import tutor.platform.AudioOutcome
import tutor.platform.AudioSession
import tutor.platform.PermissionStatus
import tutor.platform.PlayerState
import tutor.platform.RecorderState

/** The route borrows the foreground session. The host owns its lifetime and pending uploads. */
internal interface ConversationMedia {
    val recording: StateFlow<RecorderState>
    val playback: StateFlow<PlayerState>
    suspend fun current(): PermissionStatus
    suspend fun request(): PermissionStatus
    suspend fun start(maxDurationMs: Long): AudioOutcome<Unit>
    suspend fun stopRecording(): AudioOutcome<LocalMediaRef>
    suspend fun cancel()
    suspend fun play(media: LocalMediaRef): AudioOutcome<Unit>
    fun stopPlayback()
    suspend fun importReply(bytes: ByteArray): AudioOutcome<LocalMediaRef>
    suspend fun remove(media: LocalMediaRef)
    fun interrupt()
}

private class SessionMedia(private val audio: AudioSession) : ConversationMedia {
    override val recording = audio.recorder.state
    override val playback = audio.player.state
    override suspend fun current() = audio.microphone.current()
    override suspend fun request() = audio.microphone.request()
    override suspend fun start(maxDurationMs: Long) = audio.recorder.start(maxDurationMs)
    override suspend fun stopRecording() = audio.recorder.stop()
    override suspend fun cancel() = audio.recorder.cancel()
    override suspend fun play(media: LocalMediaRef) = audio.player.play(media)
    override fun stopPlayback() = audio.player.stop()
    override suspend fun importReply(bytes: ByteArray) = audio.importPlaybackWav(bytes)
    override suspend fun remove(media: LocalMediaRef) = audio.store.remove(media.id)
    override fun interrupt() = audio.interrupt()
}

/** Confined to the route's main dispatcher. Persisted turns, not UI taps, own retries. */
internal class ConversationStateHolder(
    private val repository: ConversationRepository,
    private val media: ConversationMedia,
    scope: CoroutineScope,
    private val onConsentChanged: (Boolean) -> Unit,
) {
    constructor(
        repository: ConversationRepository,
        audio: AudioSession,
        scope: CoroutineScope,
        onConsentChanged: (Boolean) -> Unit,
    ) : this(repository, SessionMedia(audio), scope, onConsentChanged)

    private val lifetime = SupervisorJob(scope.coroutineContext[Job])
    private val route = CoroutineScope(scope.coroutineContext + lifetime)
    private var closed = false
    private var foreground: Job? = null
    private var operation: Job? = null
    private var ticker: Job? = null
    private var version: String? = null
    private var persisting = false
    private var cancelRequested = false
    private var cancelling = false
    private var current: Turn? = null
    private var draft: LocalMediaRef? = null
    private var playback: LocalMediaRef? = null
    private val submit = SubmitTurnUseCase(repository)
    private val ui = MutableStateFlow(
        ConversationUiState(stage = ConversationStage.Consent, checkingConsent = true),
    )
    val state = ui.asStateFlow()

    fun onScreenStarted() {
        if (closed || !lifetime.isActive || foreground != null) return
        val active = SupervisorJob(lifetime)
        foreground = active
        route.launch(active) {
            media.playback.collect { status ->
                if (status == PlayerState.IDLE || status == PlayerState.ERROR) {
                    if (ui.value.playing) {
                        ui.update { it.copy(playing = false) }
                        releaseReply()
                    }
                }
            }
        }
        checkConsent()
    }

    fun onScreenStopped() {
        foreground?.cancel()
        foreground = null
        operation = null
        ticker = null
        cancelling = false
        persisting = false
        cancelRequested = false
        media.interrupt()
        releaseReply()
        onConsentChanged(false)
        version = null
        ui.value = ConversationUiState(stage = ConversationStage.Consent, text = ui.value.text, checkingConsent = true)
    }

    fun close() {
        if (closed) return
        closed = true
        onScreenStopped()
        lifetime.cancel()
        draft = null
        current = null
        ui.value = ConversationUiState(stage = ConversationStage.Consent, checkingConsent = true)
    }

    /** Explicit sign-out must finish any dispatched local transaction before cache deletion. */
    suspend fun closeAndJoin() {
        close()
        lifetime.join()
    }

    private fun releaseReply() {
        val clip = playback ?: return
        playback = null
        route.launch(start = CoroutineStart.UNDISPATCHED) { media.remove(clip) }
    }

    // Install the job before the first suspension. The UI can deliver the same tap twice.
    private fun run(block: suspend () -> Unit) {
        val owner = foreground ?: return
        operation?.cancel()
        val pending = route.launch(owner, start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                fail(AppError.Storage)
            }
        }
        operation = pending
        pending.start()
    }

    fun dispatch(action: ConversationAction) {
        if (foreground?.isActive != true) return
        val view = ui.value
        if (view.stage == ConversationStage.Consent) {
            if (action == view.consentAction) {
                checkConsent(if (action == ConversationAction.AcceptConsent) version else null)
            }
            return
        }
        when (action) {
            is ConversationAction.TextChanged -> if (view.showComposer) {
                ui.value = view.copy(text = action.value, error = null)
            }
            ConversationAction.SendText -> if (view.canSendText) send(TurnInput.Text(view.text))
            ConversationAction.SendVoice -> if (view.stage == ConversationStage.VoiceDraft && !view.playing) {
                draft?.let { send(TurnInput.Voice(it)) }
            }
            ConversationAction.Retry -> if (view.canRetry) retry()
            ConversationAction.Cancel -> cancel()
            ConversationAction.StartRecording -> if (view.canRecord) record()
            ConversationAction.StopRecording -> if (view.stage == ConversationStage.Recording) finishDraft()
            ConversationAction.TogglePlayback -> if (view.canPlay) playback()
            ConversationAction.AcceptConsent, ConversationAction.OpenSettings, ConversationAction.Back -> Unit
        }
    }

    private fun checkConsent(accept: String? = null, afterDenial: Boolean = false) {
        ui.value = ConversationUiState(stage = ConversationStage.Consent, text = ui.value.text, checkingConsent = true)
        version = null
        onConsentChanged(false)
        run {
            val result = if (accept == null) repository.currentConsent() else repository.acceptConsent(accept)
            currentCoroutineContext().ensureActive()
            when (result) {
                is Outcome.Err -> fail(result.error)
                is Outcome.Ok -> {
                    val policy = result.value
                    version = policy.policyVersion
                    if (!policy.accepted) {
                        discardDraft()
                        ui.update { it.copy(checkingConsent = false, canAcceptConsent = true) }
                        return@run
                    }
                    if (afterDenial) {
                        // A 403 with valid policy may be an entitlement rejection. Avoid a tight loop.
                        ui.update { it.copy(checkingConsent = false) }
                        show(snapshot())
                        fail(AppError.PermissionDenied)
                        return@run
                    }
                    val restored = snapshot()
                    val permission = permission()
                    currentCoroutineContext().ensureActive()
                    onConsentChanged(true)
                    ui.update { it.copy(checkingConsent = false, permission = permission) }
                    val clip = draft
                    if (clip != null && restored?.active != true) {
                        ui.update { it.copy(stage = ConversationStage.VoiceDraft, elapsedMs = clip.durationMs, canPlay = true) }
                    } else {
                        if (restored?.active == true) {
                            // A foreground stop can race the SQL commit. Accepted bytes now belong to the outbox.
                            draft = null
                            ui.update { it.copy(text = "") }
                        }
                        show(restored)
                        poll()
                    }
                }
            }
        }
    }

    private suspend fun snapshot(): Turn? {
        val rows = repository.observeTurns().first()
        currentCoroutineContext().ensureActive()
        return rows.lastOrNull { it.active } ?: rows.lastOrNull()
    }

    private fun show(item: Turn?) {
        current = item
        val view = ConversationUiState(permission = ui.value.permission, text = ui.value.text)
        val reply = item?.result
        ui.value = when (item?.status) {
            null, TurnStatus.CANCELLED -> view
            TurnStatus.PENDING -> view.copy(stage = ConversationStage.Sending)
            TurnStatus.QUEUED, TurnStatus.PROCESSING -> view.copy(stage = ConversationStage.Processing)
            TurnStatus.FAILED -> view.copy(
                stage = ConversationStage.Error,
                error = when {
                    item.failureCode == "NO_SPEECH" -> "We could not hear any speech. Record again or type your reply."
                    item.input is TurnInput.Voice && !item.retryable ->
                        "Record a new message or type your reply."
                    else -> "This message could not be processed."
                },
                canRetry = item.retryable,
            )
            TurnStatus.COMPLETED -> if (reply == null) {
                view.copy(stage = ConversationStage.Error, error = "The reply is incomplete.")
            } else view.copy(
                stage = ConversationStage.Completed,
                transcript = reply.transcript,
                reply = reply.replyText,
                corrections = reply.corrections.map { UiCorrection(it.original, it.corrected, it.explanation) },
                canPlay = reply.audioAvailable,
            )
        }
    }

    private fun send(input: TurnInput) {
        ui.update { it.copy(stage = ConversationStage.Sending, error = null, canRetry = false, canPlay = false) }
        persisting = true
        cancelRequested = false
        run {
            val result = try {
                submit(input)
            } finally {
                persisting = false
            }
            currentCoroutineContext().ensureActive()
            when (result) {
                is Outcome.Err -> {
                    // Nothing committed: the user still owns this draft.
                    ui.update { it.copy(
                        stage = if (input is TurnInput.Voice) ConversationStage.VoiceDraft else ConversationStage.Idle,
                        canPlay = input is TurnInput.Voice, error = "Could not save your message. Try again.",
                    ) }
                    if (result.error == AppError.PermissionDenied) checkConsent()
                }
                is Outcome.Ok -> {
                    draft = null
                    ui.update { it.copy(text = "") }
                    show(result.value)
                    if (cancelRequested) cancel() else poll()
                }
            }
        }
    }

    private val Turn.active: Boolean
        get() = status == TurnStatus.PENDING || status == TurnStatus.QUEUED || status == TurnStatus.PROCESSING

    /** A single foreground loop. Each read is from the outbox after the writer commits. */
    private suspend fun poll() {
        var failures = 0
        var pause = 500L
        repeat(30) {
            if (current?.active != true) return
            val result = repository.syncPending()
            val latest = snapshot()
            show(latest)
            if (latest?.active != true) return
            if (result is Outcome.Err) {
                val cause = result.error
                if (cause == AppError.PermissionDenied) {
                    checkConsent(afterDenial = true)
                    return
                }
                val temporary = cause == AppError.Offline || cause is AppError.Retryable || cause is AppError.RateLimited
                failures++
                if (!temporary || failures >= 4) {
                    fail(cause)
                    return
                }
                ui.update { it.copy(error = "Waiting to reconnect…") }
                val retryAfter = (cause as? AppError.RateLimited)?.retryAfterMs
                if (retryAfter != null && retryAfter > 60_000L) {
                    fail(cause)
                    return
                }
                delay(maxOf(retryAfter ?: 0L, pause) + Random.nextLong(125))
            } else {
                failures = 0
                delay(pause + Random.nextLong(125))
            }
            pause = minOf(pause * 2, 5_000L)
        }
        fail(AppError.Offline)
    }

    private fun fail(error: AppError) {
        val message = when (error) {
            AppError.Offline -> "You're offline. Check your connection and try again."
            AppError.Unauthorized -> "Your session expired. Go back and reconnect."
            is AppError.RateLimited -> "Please wait a little before trying again."
            AppError.Storage -> "Couldn't open the conversation on this device."
            else -> "Couldn't finish this request. Please try again."
        }
        if (ui.value.stage == ConversationStage.Consent) {
            ui.update { it.copy(checkingConsent = false, canAcceptConsent = false, error = message) }
        } else {
            ui.update { it.copy(
                stage = ConversationStage.Error,
                playing = false, canPlay = false,
                error = message,
                canRetry = current?.active == true || current?.retryable == true,
            ) }
        }
    }

    private fun retry() {
        val item = current ?: return
        ui.update { it.copy(stage = ConversationStage.Sending, error = null, canRetry = false) }
        run {
            when (val result = repository.retryPending(item.clientTurnId)) {
                is Outcome.Ok -> {
                    show(snapshot())
                    poll()
                }
                is Outcome.Err -> if (result.error == AppError.PermissionDenied) checkConsent() else fail(result.error)
            }
        }
    }

    private fun cancel() {
        if (persisting) {
            // Complete the local write, then cancel its stable ID before the first HTTP request.
            cancelRequested = true
            return
        }
        val view = ui.value
        when (view.stage) {
            ConversationStage.Recording, ConversationStage.VoiceDraft -> {
                ticker?.cancel()
                media.interrupt()
                ui.value = ConversationUiState(permission = view.permission)
                run { media.cancel(); discardDraft() }
            }
            ConversationStage.Sending, ConversationStage.Processing, ConversationStage.Error -> {
                val item = current ?: return
                if (!item.active) {
                    show(null)
                    return
                }
                if (cancelling) return
                cancelling = true
                ui.update { it.copy(stage = ConversationStage.Processing, canRetry = false, error = null) }
                run {
                    try {
                        val outcome = repository.cancel(item.clientTurnId)
                        show(snapshot())
                        if (current?.active == true) {
                            if (outcome is Outcome.Err && outcome.error == AppError.PermissionDenied) {
                                checkConsent()
                            } else poll()
                        }
                    } finally {
                        cancelling = false
                    }
                }
            }
            else -> Unit
        }
    }

    private suspend fun permission(): MicrophoneUiPermission = when (media.current()) {
        PermissionStatus.UNKNOWN -> MicrophoneUiPermission.UNKNOWN
        PermissionStatus.GRANTED -> MicrophoneUiPermission.READY
        PermissionStatus.DENIED -> MicrophoneUiPermission.DENIED
        PermissionStatus.RESTRICTED -> MicrophoneUiPermission.RESTRICTED
    }

    private fun record() {
        ui.update { it.copy(stage = ConversationStage.Recording, elapsedMs = 0L, error = null, canPlay = false) }
        run {
            val permission = media.request()
            currentCoroutineContext().ensureActive()
            if (permission != PermissionStatus.GRANTED) {
                recordingError(if (permission == PermissionStatus.RESTRICTED) {
                    MicrophoneUiPermission.RESTRICTED
                } else MicrophoneUiPermission.DENIED)
                return@run
            }
            if (media.start(60_000L) is AudioOutcome.Err) {
                recordingError(permission())
                return@run
            }
            ui.update { it.copy(permission = MicrophoneUiPermission.READY) }
            ticker = route.launch(foreground ?: return@run) {
                while (isActive && media.recording.value == RecorderState.RECORDING) {
                    delay(200)
                    ui.update { it.copy(elapsedMs = (it.elapsedMs + 200).coerceAtMost(60_000L)) }
                }
            }
            // AudioSession stores an automatic stop result until recorder.stop() consumes it.
            when (media.recording.first { it != RecorderState.RECORDING }) {
                RecorderState.IDLE -> capture()
                else -> recordingError(permission())
            }
        }
    }

    private fun finishDraft() {
        if (media.recording.value == RecorderState.RECORDING) run { capture() }
    }

    private suspend fun capture() {
        ticker?.cancel()
        when (val result = media.stopRecording()) {
            is AudioOutcome.Ok -> {
                draft = result.value
                ui.update { it.copy(
                    stage = ConversationStage.VoiceDraft, elapsedMs = result.value.durationMs,
                    canPlay = true, playing = false, error = null,
                ) }
            }
            is AudioOutcome.Err -> recordingError(permission())
        }
    }

    private fun recordingError(permission: MicrophoneUiPermission) {
        ticker?.cancel()
        media.interrupt()
        ui.update { it.copy(
            stage = ConversationStage.Idle,
            permission = permission,
            elapsedMs = 0L,
            error = "Recording stopped. You can type your reply.",
        ) }
    }

    private suspend fun discardDraft() {
        val clip = draft ?: return
        draft = null
        media.remove(clip)
    }

    private fun playback() {
        if (ui.value.playing) {
            operation?.cancel()
            media.stopPlayback()
            releaseReply()
            ui.update { it.copy(playing = false) }
            return
        }
        ui.update { it.copy(playing = true, error = null) }
        run {
            val clip = draft ?: loadPlayback()
            currentCoroutineContext().ensureActive()
            if (clip == null || media.play(clip) is AudioOutcome.Err) {
                releaseReply()
                ui.update { it.copy(playing = false, error = "Audio isn't available. You can still read the reply.") }
            }
        }
    }

    private suspend fun loadPlayback(): LocalMediaRef? {
        val id = current?.clientTurnId ?: return null
        val data = repository.replyAudio(id)
        currentCoroutineContext().ensureActive()
        if (data is Outcome.Err && data.error == AppError.PermissionDenied) {
            checkConsent()
            return null
        }
        if (data !is Outcome.Ok) return null
        val result = media.importReply(data.value)
        return when (result) {
            is AudioOutcome.Ok -> result.value.also { playback = it }
            is AudioOutcome.Err -> null
        }
    }
}
