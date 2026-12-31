package tutor

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*
import tutor.domain.*

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationTest {
    private class Device : PersonalSpeech, PersonalTutor {
        var requests = 0
        var mixed = false
        var translations = 0
        var speaks = 0
        var recording = CompletableDeferred<String>()
        override suspend fun prepare() = true
        override suspend fun downloadProgress() = 1f
        override suspend fun suggest(reply: String) = "I saw a comedy."
        override suspend fun translate(reply: String): String {
            translations++
            return "Какой фильм?"
        }
        override suspend fun answer(user: String, history: List<PersonalTurn>): PersonalAnswer {
            requests++
            return PersonalAnswer("Which movie?", emptyList())
        }
        override suspend fun recognizeEnglish(autoFinish: Boolean, mixedLanguage: Boolean, onPreview: (String) -> Unit,
            onTranscribing: () -> Unit): String {
            mixed = mixedLanguage
            onPreview("I saw")
            val text = recording.await()
            onTranscribing()
            return text
        }
        override fun stopListening() { recording.complete("I saw a film.") }
        override suspend fun speakEnglish(text: String): Boolean {
            speaks++
            delay(1000)
            return true
        }
        override fun stop() = Unit
    }

    @Test fun mixedLanguageDictationIsOptIn() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        assertFalse(chat.mixedLanguage)
        chat.mixedLanguage = true
        chat.record()
        runCurrent()
        assertTrue(device.mixed)
        chat.cancel()
    }

    @Test fun editDictationThenSendAndReuseTranslation() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.record()
        runCurrent()
        assertEquals("I saw", chat.caption)
        chat.finish(false)
        runCurrent()
        assertEquals(0, device.requests)
        assertEquals("I saw a film.", chat.draft)
        chat.send()
        advanceUntilIdle()
        chat.toggleTranslation(0)
        runCurrent()
        assertEquals("Какой фильм?", chat.messages.single().translation)
        chat.toggleTranslation(0)
        chat.toggleTranslation(0)
        assertEquals(1, device.translations)
        chat.hint()
        runCurrent()
        assertEquals("I saw a comedy.", chat.draft)
        assertEquals(1, device.requests)
    }

    @Test fun mutedCallNeverSubmitsCancelledAudio() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.beginCall()
        chat.record()
        runCurrent()
        chat.toggleMic()
        device.stopListening()
        runCurrent()
        assertTrue(chat.idle)
        assertEquals(0, device.requests)
        chat.hangup()
        assertNotNull(chat.messages.single().duration)
    }

    @Test fun typingInMinimizedCallStopsRecordingAndKeepsDraft() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.beginCall()
        chat.mini = true
        chat.record()
        runCurrent()
        chat.edit("My own answer")
        device.stopListening()
        runCurrent()
        assertTrue(chat.muted)
        assertTrue(chat.idle)
        assertEquals(0, device.requests)
        chat.hangup()
        assertEquals("My own answer", chat.draft)
    }

    @Test fun interruptKeepsTranscriptAndSpeakerOffSuppressesPlayback() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.beginCall()
        device.stopListening()
        chat.record()
        runCurrent()
        assertEquals(Phase.Speaking, chat.phase)
        chat.toggleSpeaker()
        chat.record()
        runCurrent()
        assertEquals(1, device.speaks)
        assertEquals(2, chat.messages.count { it.answer != null })
        chat.hangup()
        chat.reset()
        assertTrue(chat.messages.isEmpty())
    }
}
