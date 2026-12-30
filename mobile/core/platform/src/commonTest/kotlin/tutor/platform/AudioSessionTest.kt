package tutor.platform

import kotlinx.coroutines.test.runTest
import tutor.model.AudioBlobId
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AudioSessionTest {
    private class Fixture : MicrophonePermission, AudioDevice, AudioFiles {
        var consent = true
        var permission = PermissionStatus.GRANTED
        var live = false
        var playing = false
        var failStart = false
        var now = 0L
        var bytes = wav(ByteArray(3200) { 1 })
        val files = mutableMapOf<String, ByteArray>()
        var starts = 0
        var requests = 0

        override suspend fun current() = permission
        override suspend fun request(): PermissionStatus {
            requests++
            return permission
        }

        override fun capture(durationMs: Long) {
            starts++
            live = true
            check(!failStart)
        }

        override fun finish() = bytes
        override fun releaseCapture() { live = false }
        override fun play(id: String) { playing = true }
        override fun pause() { playing = false }
        override fun releasePlayback() { playing = false }
        override fun isPlaying() = playing
        override fun isRecording() = live
        override fun close() {}
        override fun save(bytes: ByteArray): String = "fixture".also { files[it] = bytes }
        override fun exists(id: String) = id in files
        override fun read(id: String, maxBytes: Int) = files.getValue(id).also { require(it.size <= maxBytes) }
        override fun delete(id: String) { files.remove(id) }
        override fun clear() { files.clear() }
    }

    @Test
    fun permissionAloneDoesNotAuthorizeCapture() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { fake.consent }, backgroundScope) { fake.now }
        fake.consent = false
        assertEquals(AudioOutcome.Err(AudioFailure.PermissionDenied), session.recorder.start(500))
        fake.consent = true
        fake.permission = PermissionStatus.DENIED
        assertEquals(AudioOutcome.Err(AudioFailure.PermissionDenied), session.recorder.start(500))
        assertEquals(0, fake.starts)
        assertEquals(0, fake.requests)
        session.close()
    }

    @Test
    fun stopPlayPauseAndUploadCleanup() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { true }, backgroundScope) { fake.now }
        assertIs<AudioOutcome.Ok<Unit>>(session.recorder.start(100))
        val ref = assertIs<AudioOutcome.Ok<*>>(session.recorder.stop()).value as tutor.model.LocalMediaRef
        assertEquals("audio/wav", ref.mimeType)
        assertEquals(100L, ref.durationMs)
        assertEquals(3244L, ref.sizeBytes)
        assertFalse(fake.live)
        assertFails { session.store.readBounded(ref.id, 3243) }
        assertContentEquals(fake.bytes, session.store.readBounded(ref.id, 3244))
        assertIs<AudioOutcome.Ok<Unit>>(session.player.play(ref))
        session.player.pause()
        assertEquals(PlayerState.PAUSED, session.player.state.value)
        session.player.stop()
        session.uploadAccepted(ref.id)
        assertFalse(session.store.exists(ref.id))
        assertTrue(fake.files.isEmpty())
        assertFails { session.store.readBounded(AudioBlobId("../foreign"), 200) }
        session.close()
    }

    @Test
    fun interruptionsAndCancellationDiscardPartialAudio() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { true }, backgroundScope) { fake.now }
        session.recorder.start(1000)
        session.interrupt()
        assertEquals(RecorderState.INTERRUPTED, session.recorder.state.value)
        assertFalse(fake.live)
        assertIs<AudioOutcome.Err>(session.recorder.stop())
        session.recorder.start(200)
        session.recorder.cancel()
        assertEquals(RecorderState.IDLE, session.recorder.state.value)
        assertFalse(fake.live)
        assertTrue(fake.files.isEmpty())
        session.close()
        assertIs<AudioOutcome.Err>(session.recorder.start(500))
    }

    @Test
    fun expiryAndLimitDoNotLeakFiles() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { true }, backgroundScope) { fake.now }
        assertIs<AudioOutcome.Err>(session.recorder.start(60001))
        assertEquals(0, fake.starts)
        session.recorder.start(50)
        assertEquals(AudioOutcome.Err(AudioFailure.LimitReached), session.recorder.stop())
        assertTrue(fake.files.isEmpty())
        session.recorder.start(100)
        val ref = assertIs<AudioOutcome.Ok<tutor.model.LocalMediaRef>>(session.recorder.stop()).value
        fake.now = 86_400_000
        assertFalse(session.store.exists(ref.id))
        assertTrue(fake.files.isEmpty())
        session.close()
    }

    @Test
    fun startupFailureAndConsentRevocationReleaseMicrophone() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { fake.consent }, backgroundScope) { fake.now }
        fake.failStart = true
        assertIs<AudioOutcome.Err>(session.recorder.start(500))
        assertFalse(fake.live)
        fake.failStart = false
        session.recorder.start(500)
        fake.consent = false
        testScheduler.advanceTimeBy(51)
        assertFalse(fake.live)
        assertEquals(RecorderState.INTERRUPTED, session.recorder.state.value)
        assertTrue(fake.files.isEmpty())
        session.close()
    }

    @Test
    fun automaticStopIsBoundedAndLogicalCancelDeletesPendingDraft() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { true }, backgroundScope) { fake.now }
        session.recorder.start(100)
        testScheduler.advanceTimeBy(101)
        assertFalse(fake.live)
        assertEquals(1, fake.files.size)
        session.recorder.cancel()
        assertTrue(fake.files.isEmpty())
        session.recorder.start(100)
        testScheduler.advanceTimeBy(101)
        assertIs<AudioOutcome.Ok<*>>(session.recorder.stop())
        assertIs<AudioOutcome.Err>(session.recorder.stop())
        session.close()
        assertTrue(fake.files.isEmpty())
    }

    @Test
    fun invalidWavIsNeverPublished() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { true }, backgroundScope) { fake.now }
        val valid = fake.bytes
        for (invalid in listOf(
            ByteArray(HEADER - 1),
            valid.copyOf().apply { this[24] = 0 },
            valid.copyOf().apply { this[22] = 2 },
            valid.copyOf().apply { this[40] = 0 },
        )) {
            fake.bytes = invalid
            session.recorder.start(500)
            assertIs<AudioOutcome.Err>(session.recorder.stop())
            assertFalse(fake.live)
            assertTrue(fake.files.isEmpty())
        }
        session.close()
    }

    @Test
    fun foreignIdAndForgedMetadataAreRejectedBeforePlayback() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { true }, backgroundScope) { fake.now }
        session.recorder.start(100)
        val media = assertIs<AudioOutcome.Ok<tutor.model.LocalMediaRef>>(session.recorder.stop()).value
        assertIs<AudioOutcome.Err>(session.player.play(media.copy(id = AudioBlobId("../foreign"))))
        assertIs<AudioOutcome.Err>(session.player.play(media.copy(sizeBytes = 1)))
        assertFalse(fake.playing)
        session.close()
    }

    @Test
    fun paddedNativeWavBecomesCanonical() {
        val original = wav(ByteArray(3200) { 1 })
        val padded = ByteArray(original.size + 10)
        original.copyInto(padded, endIndex = 36)
        "JUNK".encodeToByteArray().copyInto(padded, 36)
        padded[40] = 2
        original.copyInto(padded, 46, 36)
        padded[4] = (padded[4] + 10).toByte()
        assertContentEquals(original, wav(pcmFromWav(padded)))
    }

    @Test
    fun fullMinuteAndCacheEviction() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { true }, backgroundScope) { fake.now }
        fake.bytes = wav(ByteArray(1_920_000) { 42 })
        session.recorder.start(60_000)
        val media = assertIs<AudioOutcome.Ok<tutor.model.LocalMediaRef>>(session.recorder.stop()).value
        assertEquals(60_000L, media.durationMs)
        assertEquals(1_920_044L, media.sizeBytes)
        assertFails { wav(ByteArray(1_920_002)) }
        fake.files.clear()
        assertFalse(session.store.exists(media.id))
        assertIs<AudioOutcome.Err>(session.player.play(media))
        session.close()
    }
    @Test
    fun serverReplySupportsNativeRateAndCleansUp() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { false }, backgroundScope)
        val bytes = wav(ByteArray(44100) { 1 })
        fun field(at: Int, value: Int) { repeat(4) { bytes[at + it] = (value ushr (8 * it)).toByte() } }
        field(24, 22050)
        field(28, 44100)
        val ref = assertIs<AudioOutcome.Ok<tutor.model.LocalMediaRef>>(session.importPlaybackWav(bytes)).value
        assertEquals(1000L, ref.durationMs)
        assertIs<AudioOutcome.Ok<Unit>>(session.player.play(ref))
        assertTrue(fake.playing)
        session.close()
        assertFalse(fake.playing)
        assertTrue(fake.files.isEmpty())
        assertIs<AudioOutcome.Err>(session.importPlaybackWav(bytes))
    }

    @Test
    fun malformedReplyNeverCreatesFile() = runTest {
        val fake = Fixture()
        val session = AudioSession(fake, fake, fake, { true }, backgroundScope)
        for (bytes in listOf(ByteArray(10), fake.bytes.copyOf().apply { this[24] = 0 },
            fake.bytes.copyOf().apply { this[40] = -1; this[43] = 127 })) {
            assertIs<AudioOutcome.Err>(session.importPlaybackWav(bytes))
            assertTrue(fake.files.isEmpty())
        }
        session.close()
    }

}
