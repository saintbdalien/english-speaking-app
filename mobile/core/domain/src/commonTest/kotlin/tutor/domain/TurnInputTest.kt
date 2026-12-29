package tutor.domain

import kotlin.test.*
import tutor.model.AudioBlobId
import tutor.model.LocalMediaRef
import tutor.model.TurnInput

class TurnInputTest {
    @Test
    fun limitsMatchTheVoiceAndTextContracts() {
        val maximum = LocalMediaRef(AudioBlobId("opaque"), "audio/wav", 60_000, 1_920_044)
        assertTrue(TurnInput.Voice(maximum).valid())
        assertFalse(TurnInput.Voice(maximum.copy(durationMs = 60_001)).valid())
        assertFalse(TurnInput.Voice(maximum.copy(mimeType = "audio/mp4")).valid())
        assertFalse(TurnInput.Voice(maximum.copy(sizeBytes = 1_920_046)).valid())
        assertFalse(TurnInput.Voice(maximum.copy(durationMs = 1)).valid())
        assertFalse(TurnInput.Text(" ").valid())
        assertFalse(TurnInput.Text("a".repeat(2001)).valid())
        assertTrue(TurnInput.Text("a".repeat(2000)).valid())
        assertTrue(TurnInput.Text("🙂".repeat(2000)).valid())
        assertFalse(TurnInput.Text("\uD800").valid())
    }
}
