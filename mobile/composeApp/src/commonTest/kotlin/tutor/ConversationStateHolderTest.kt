package tutor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import tutor.domain.AppError
import tutor.domain.ConversationRepository
import tutor.domain.Outcome
import tutor.model.AudioBlobId
import tutor.model.Correction
import tutor.model.LocalMediaRef
import tutor.model.SpeechConsent
import tutor.model.Turn
import tutor.model.TurnInput
import tutor.model.TurnResult
import tutor.model.TurnStatus
import tutor.platform.AudioOutcome
import tutor.platform.PermissionStatus
import tutor.platform.PlayerState
import tutor.platform.RecorderState

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationStateHolderTest {
    private class Repo : ConversationRepository {
        val rows = MutableStateFlow<List<Turn>>(emptyList())
        var accepted = true
        var online = true
        var accepts = 0
        var sends = 0
        var syncs = 0
        var retries = 0
        var cancels = 0
        var receipt: CompletableDeferred<Unit>? = null
        var download = 0
        var sync: suspend () -> Outcome<Unit> = { Outcome.Ok(Unit) }

        override suspend fun currentConsent() = if (online) Outcome.Ok(SpeechConsent("pilot-1", accepted))
            else Outcome.Err(AppError.Offline)

        override suspend fun acceptConsent(policyVersion: String): Outcome<SpeechConsent> {
            assertEquals("pilot-1", policyVersion)
            accepts++
            accepted = true
            return currentConsent()
        }

        override fun observeTurns() = rows
        override suspend fun enqueueTurn(input: TurnInput, requestTts: Boolean): Outcome<Turn> {
            sends++
            receipt?.await()
            val item = Turn("client", null, input, TurnStatus.PENDING)
            rows.value = listOf(item)
            return Outcome.Ok(item)
        }

        override suspend fun syncPending(): Outcome<Unit> {
            syncs++
            return sync()
        }

        override suspend fun retryPending(id: String): Outcome<Unit> {
            retries++
            assertEquals(rows.value.last().clientTurnId, id)
            return Outcome.Ok(Unit)
        }

        override suspend fun cancel(id: String): Outcome<Unit> {
            cancels++
            assertEquals(rows.value.last().clientTurnId, id)
            rows.value = listOf(rows.value.last().copy(status = TurnStatus.CANCELLED))
            return Outcome.Ok(Unit)
        }

        override suspend fun replyAudio(id: String): Outcome<ByteArray> {
            download++
            return Outcome.Ok(byteArrayOf(1))
        }

        fun complete() {
            val result = TurnResult(
                "Yesterday I go", "What did you do?", listOf(Correction("go", "went", "Past simple")),
                1200, "estimated_voiced", true,
            )
            rows.value = listOf(rows.value.last().copy(status = TurnStatus.COMPLETED, result = result))
        }
    }

    private class Audio : ConversationMedia {
        val clip = LocalMediaRef(AudioBlobId("recorded"), "audio/wav", 1000, 32044)
        var permission = PermissionStatus.GRANTED
        var prompted = 0
        var recordings = 0
        override val recording = MutableStateFlow(RecorderState.IDLE)
        override val playback = MutableStateFlow(PlayerState.IDLE)
        val removed = mutableListOf<AudioBlobId>()
        override suspend fun current() = permission
        override suspend fun request(): PermissionStatus { prompted++; return permission }
        override suspend fun start(maxDurationMs: Long): AudioOutcome<Unit> {
            recordings++
            recording.value = RecorderState.RECORDING
            return AudioOutcome.Ok(Unit)
        }
        override suspend fun stopRecording(): AudioOutcome<LocalMediaRef> {
            recording.value = RecorderState.IDLE
            return AudioOutcome.Ok(clip)
        }
        override suspend fun cancel() { recording.value = RecorderState.IDLE }
        override suspend fun play(media: LocalMediaRef): AudioOutcome<Unit> {
            playback.value = PlayerState.PLAYING
            return AudioOutcome.Ok(Unit)
        }
        override fun stopPlayback() { playback.value = PlayerState.IDLE }
        override fun interrupt() {
            stopPlayback()
            if (recording.value == RecorderState.RECORDING) recording.value = RecorderState.INTERRUPTED
        }
        override suspend fun importReply(bytes: ByteArray) = AudioOutcome.Ok(clip.copy(id = AudioBlobId("playback")))
        override suspend fun remove(media: LocalMediaRef) { removed += media.id }
    }

    @Test
    fun blockedUntilCurrentPolicyAndExplicitAcceptance() = runTest {
        val repo = Repo().apply { online = false; accepted = false }
        val audio = Audio()
        val receipts = mutableListOf<Boolean>()
        val holder = ConversationStateHolder(repo, audio, backgroundScope) { receipts.add(it) }
        holder.onScreenStarted()
        runCurrent()
        assertEquals(ConversationAction.Retry, holder.state.value.consentAction)
        holder.dispatch(ConversationAction.StartRecording)
        holder.dispatch(ConversationAction.AcceptConsent)
        assertEquals(0, audio.prompted)
        assertEquals(0, repo.accepts)
        repo.online = true
        holder.dispatch(ConversationAction.Retry)
        runCurrent()
        assertEquals(ConversationAction.AcceptConsent, holder.state.value.consentAction)
        repeat(2) { holder.dispatch(ConversationAction.AcceptConsent) }
        runCurrent()
        assertEquals(1, repo.accepts)
        assertTrue(receipts.last())
        assertEquals(ConversationStage.Idle, holder.state.value.stage)
        holder.close()
        assertFalse(receipts.last())
    }

    @Test
    fun doubleTapPreservesDraftUntilPersistedAndResumesWithoutResubmission() = runTest {
        val repo = Repo()
        val holder = ConversationStateHolder(repo, Audio(), backgroundScope) {}
        holder.onScreenStarted()
        runCurrent()
        repo.receipt = CompletableDeferred()
        holder.dispatch(ConversationAction.TextChanged("  Yesterday I go  "))
        repeat(2) { holder.dispatch(ConversationAction.SendText) }
        runCurrent()
        assertEquals(1, repo.sends)
        assertEquals("  Yesterday I go  ", holder.state.value.text)
        repo.receipt!!.complete(Unit)
        runCurrent()
        assertEquals("", holder.state.value.text)
        assertEquals(TurnInput.Text("Yesterday I go"), repo.rows.value.single().input)
        holder.onScreenStopped()
        val requests = repo.syncs
        advanceTimeBy(45_000)
        runCurrent()
        assertEquals(requests, repo.syncs)
        repo.sync = { repo.complete(); Outcome.Ok(Unit) }
        holder.onScreenStarted()
        runCurrent()
        assertEquals(1, repo.sends)
        assertEquals(ConversationStage.Completed, holder.state.value.stage)
        assertEquals("went", holder.state.value.corrections.single().corrected)
        assertTrue(holder.state.value.canPlay)
        holder.close()
    }

    @Test
    fun pendingRetriesAreBoundedAndCancelTargetsThePersistedTurn() = runTest {
        val repo = Repo()
        repo.rows.value = listOf(Turn("existing", null, TurnInput.Text("Hi"), TurnStatus.PENDING))
        repo.sync = { Outcome.Err(AppError.Offline) }
        val holder = ConversationStateHolder(repo, Audio(), backgroundScope) {}
        holder.onScreenStarted()
        advanceTimeBy(180_000)
        runCurrent()
        assertTrue(repo.syncs in 2..6)
        assertTrue(holder.state.value.canRetry)
        repeat(2) { holder.dispatch(ConversationAction.Retry) }
        runCurrent()
        assertEquals(1, repo.retries)
        repeat(2) { holder.dispatch(ConversationAction.Cancel) }
        runCurrent()
        assertEquals(1, repo.cancels)
        assertEquals(0, repo.sends)
        assertEquals(ConversationStage.Idle, holder.state.value.stage)
        holder.close()
    }

    @Test
    fun deniedPermissionFallsBackToTextWithoutStartingCapture() = runTest {
        val repo = Repo()
        val audio = Audio().apply { permission = PermissionStatus.UNKNOWN }
        val holder = ConversationStateHolder(repo, audio, backgroundScope) {}
        holder.onScreenStarted()
        runCurrent()
        audio.permission = PermissionStatus.DENIED
        holder.dispatch(ConversationAction.StartRecording)
        runCurrent()
        assertTrue(holder.state.value.showSettings)
        assertEquals(0, audio.recordings)
        holder.dispatch(ConversationAction.TextChanged("hello"))
        assertTrue(holder.state.value.canSendText)
        holder.close()
    }

    @Test
    fun automaticStopRequiresConfirmationAndInterruptionDoesNotSend() = runTest {
        val repo = Repo()
        val audio = Audio()
        val holder = ConversationStateHolder(repo, audio, backgroundScope) {}
        holder.onScreenStarted()
        runCurrent()
        holder.dispatch(ConversationAction.StartRecording)
        runCurrent()
        assertEquals(ConversationStage.Recording, holder.state.value.stage)
        advanceTimeBy(1400)
        runCurrent()
        assertTrue(holder.state.value.elapsedMs >= 1000)
        audio.recording.value = RecorderState.IDLE
        runCurrent()
        assertEquals(ConversationStage.VoiceDraft, holder.state.value.stage)
        assertEquals(0, repo.sends)
        holder.dispatch(ConversationAction.Cancel)
        runCurrent()
        assertTrue(audio.clip.id in audio.removed)
        holder.dispatch(ConversationAction.StartRecording)
        runCurrent()
        holder.onScreenStopped()
        assertEquals(RecorderState.INTERRUPTED, audio.recording.value)
        holder.onScreenStarted()
        runCurrent()
        holder.dispatch(ConversationAction.StartRecording)
        runCurrent()
        holder.dispatch(ConversationAction.StopRecording)
        runCurrent()
        repeat(2) { holder.dispatch(ConversationAction.SendVoice) }
        runCurrent()
        assertEquals(1, repo.sends)
        assertEquals(TurnInput.Voice(audio.clip), repo.rows.value.single().input)
        holder.close()
    }

    @Test
    fun playbackUsesClientIdAndIsStoppedOnBackground() = runTest {
        val audio = Audio()
        val repo = Repo()
        repo.rows.value = listOf(Turn("client", "server", null, TurnStatus.QUEUED))
        repo.complete()
        val holder = ConversationStateHolder(repo, audio, backgroundScope) {}
        holder.onScreenStarted()
        runCurrent()
        holder.dispatch(ConversationAction.TogglePlayback)
        runCurrent()
        assertTrue(holder.state.value.playing)
        assertEquals(1, repo.download)
        holder.onScreenStopped()
        assertEquals(PlayerState.IDLE, audio.playback.value)
        holder.close()
    }

    @Test
    fun cancelDuringCommitNeverStartsRemoteSubmit() = runTest {
        val repo = Repo().apply { receipt = CompletableDeferred() }
        val holder = ConversationStateHolder(repo, Audio(), backgroundScope) {}
        holder.onScreenStarted()
        runCurrent()
        holder.dispatch(ConversationAction.TextChanged("My reply"))
        holder.dispatch(ConversationAction.SendText)
        runCurrent()
        repeat(2) { holder.dispatch(ConversationAction.Cancel) }
        repo.receipt!!.complete(Unit)
        runCurrent()
        assertEquals(1, repo.cancels)
        assertEquals(0, repo.syncs)
        assertEquals(ConversationStage.Idle, holder.state.value.stage)
        holder.close()
    }

    @Test
    fun rateLimitWaitsOnServerAndDoesNotRunAfterClose() = runTest {
        val repo = Repo()
        repo.rows.value = listOf(Turn("id", "server", null, TurnStatus.QUEUED))
        repo.sync = { Outcome.Err(AppError.RateLimited(6000)) }
        val holder = ConversationStateHolder(repo, Audio(), backgroundScope) {}
        holder.onScreenStarted()
        runCurrent()
        advanceTimeBy(5900)
        runCurrent()
        assertEquals(1, repo.syncs)
        holder.close()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, repo.syncs)
    }

    @Test
    fun forbiddenStopsPollingAndRequiresNewExplicitConsent() = runTest {
        val repo = Repo()
        repo.sync = {
            repo.accepted = false
            Outcome.Err(AppError.PermissionDenied)
        }
        val holder = ConversationStateHolder(repo, Audio(), backgroundScope) {}
        holder.onScreenStarted()
        runCurrent()
        holder.dispatch(ConversationAction.TextChanged("Please correct this."))
        holder.dispatch(ConversationAction.SendText)
        runCurrent()
        assertEquals(ConversationStage.Consent, holder.state.value.stage)
        assertEquals(0, repo.accepts)
        advanceTimeBy(60_000)
        assertEquals(1, repo.syncs)
        repo.sync = { repo.complete(); Outcome.Ok(Unit) }
        holder.dispatch(ConversationAction.AcceptConsent)
        runCurrent()
        assertEquals(1, repo.sends)
        assertEquals(ConversationStage.Completed, holder.state.value.stage)
        holder.close()
    }
}
