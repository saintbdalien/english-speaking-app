package tutor

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*
import tutor.domain.*

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationTest {
    private class Device : PersonalSpeech, PersonalTutor {
        var suggestions = 0
        override suspend fun lookup(russian: String) = if (russian == "выставка") "exhibition" else error("unknown")
        var review: CompletableDeferred<List<PersonalCorrection>>? = null
        var reviews = 0
        val spoken = mutableListOf<String>()
        var answerGate: CompletableDeferred<Unit>? = null
        override suspend fun review(user: String): List<PersonalCorrection> {
            reviews++
            return review?.await().orEmpty()
        }
        var finalGate: CompletableDeferred<Unit>? = null
        var requests = 0
        var mixed = false
        var translations = 0
        var translationGate: CompletableDeferred<Unit>? = null
        var speaks = 0
        var recording = CompletableDeferred<String>()
        override suspend fun prepare() = true
        override suspend fun downloadProgress() = 1f
        override suspend fun suggest(reply: String): String {
            suggestions++
            return "I saw a comedy."
        }
        override suspend fun translate(reply: String): String {
            translations++
            translationGate?.await()
            return "Какой фильм?"
        }
        override suspend fun answer(user: String, history: List<PersonalTurn>): PersonalAnswer {
            requests++
            answerGate?.await()
            return PersonalAnswer("Which movie?", emptyList())
        }
        override suspend fun recognizeEnglish(autoFinish: Boolean, mixedLanguage: Boolean, onPreview: (String) -> Unit,
            onTranscribing: () -> Unit): String {
            mixed = mixedLanguage
            onPreview("I saw")
            val text = recording.await()
            onTranscribing()
            finalGate?.await()
            return text
        }
        override fun stopListening() { recording.complete("I saw a film.") }
        override suspend fun speakEnglish(text: String): Boolean {
            speaks++
            spoken.add(text)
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
        chat.hint(HintLevel.Answer)
        runCurrent()
        chat.insertHint()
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

    @Test fun graduatedHintsReuseOneAnswerAndRespectDraft() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.messages.add(Message(answer = PersonalAnswer("What did you watch?", emptyList())))
        chat.edit("Yesterday")
        chat.hint(HintLevel.Word)
        runCurrent()
        assertEquals("comedy", chat.hintText)
        chat.hint(HintLevel.Start)
        runCurrent()
        assertEquals("I saw a", chat.hintText)
        assertEquals(1, device.suggestions)
        assertEquals("Yesterday", chat.draft)
        chat.insertHint()
        assertEquals("Yesterday I saw a", chat.draft)
        assertEquals(0, device.requests)
    }

    @Test fun matchesOnlyExplicitRussianLookup() {
        assertEquals("хлеб", requestedWord("Как сказать по-английски «хлеб»?"))
        assertNull(requestedWord("I want to buy хлеб"))
    }

    @Test fun spokenLookupPausesCallWithoutSendingOrLosingDraft() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.edit("My draft")
        chat.beginCall()
        device.recording.complete("Yesterday I went to the... как будет выставка?")
        chat.record()
        runCurrent()
        assertTrue(chat.hintsOpen)
        assertTrue(chat.muted)
        assertEquals("exhibition", chat.hintText)
        assertEquals(0, device.requests)
        chat.closeHints()
        assertFalse(chat.muted)
        chat.hangup()
        assertEquals("My draft", chat.draft)
        assertNull(chat.summary)
    }

    @Test fun summaryOnlyCountsCurrentCallAndUsesRealCorrections() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.messages.add(Message(user = "Earlier text"))
        chat.beginCall()
        val fix = PersonalCorrection("go", "went", "Прошедшее время")
        chat.messages.add(Message("I go yesterday.", PersonalAnswer("Where?", listOf(fix))))
        chat.messages.add(Message("I'm here, спасибо!"))
        chat.hangup()
        val summary = assertNotNull(chat.summary)
        assertEquals(2, summary.turns)
        assertEquals(5, summary.words)
        assertEquals("I ___ yesterday.", summary.cards.single().prompt)
        assertTrue(summary.cards.single().accepts(" Went! "))
        assertFalse(summary.cards.single().accepts("go"))
        chat.reset()
        assertNull(chat.summary)
    }

    @Test fun failedFinalRecognitionPreservesPartialForReviewOnly() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.beginCall()
        device.recording.completeExceptionally(IllegalStateException("timeout"))
        chat.record()
        runCurrent()
        assertTrue(chat.muted && chat.mini)
        assertEquals("I saw", chat.draft)
        assertFalse(chat.error.orEmpty().contains("доступ"))
        assertEquals(0, device.requests)
        chat.hangup()
    }

    @Test fun permissionFailureDoesNotRecoverOldSpeech() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        device.recording.completeExceptionally(MicrophoneDenied())
        chat.record()
        runCurrent()
        assertTrue(chat.error.orEmpty().contains("доступ"))
        assertEquals("", chat.draft)
        assertEquals(0, device.requests)
    }

    @Test fun pendingReviewBlocksReplyAndCannotLeakIntoNewConversation() = runTest {
        val device = Device()
        val pending = CompletableDeferred<List<PersonalCorrection>>()
        device.review = pending
        val chat = Conversation(this, device, device)
        chat.edit("I go yesterday")
        chat.send()
        runCurrent()
        assertEquals(Phase.Reviewing, chat.phase)
        assertEquals(0, device.speaks)
        assertEquals(0, device.requests)
        chat.reset()
        chat.edit("Another question")
        device.review = null
        chat.send()
        pending.complete(listOf(PersonalCorrection("go", "went", "Past")))
        advanceUntilIdle()
        assertTrue(chat.messages.single().answer!!.corrections.isEmpty())
    }

    @Test fun optionalReviewMayFailWithoutDiscardingTheAnswer() = runTest {
        val device = Device()
        device.review = CompletableDeferred<List<PersonalCorrection>>().apply {
            completeExceptionally(IllegalArgumentException())
        }
        val chat = Conversation(this, device, device)
        chat.edit("Hello")
        chat.send()
        advanceUntilIdle()
        assertEquals("Which movie?", chat.lastReply)
        assertNull(chat.error)
    }

    @Test fun correctionsAreVisibleBeforeAnswerAndSpokenFirstInCall() = runTest {
        val device = Device()
        val fix = PersonalCorrection("go", "went", "Прошедшее время")
        device.review = CompletableDeferred(listOf(fix))
        device.answerGate = CompletableDeferred()
        val chat = Conversation(this, device, device)
        chat.beginCall()
        device.recording.complete("Yesterday I go to work")
        chat.record()
        runCurrent()
        assertNull(chat.lastReply)
        assertEquals(listOf(fix), chat.messages.single().corrections)
        assertEquals(listOf("Try saying: Yesterday I went to work"), device.spoken)
        device.answerGate!!.complete(Unit)
        advanceTimeBy(1100)
        assertEquals("Which movie?", device.spoken.last())
        assertEquals(listOf(fix), chat.messages.single().answer!!.corrections)
        chat.hangup()
        assertEquals(fix, chat.summary!!.cards.single().fix)
    }

    @Test fun switchingOffSkipsReviewAcrossResetAndCalls() = runTest {
        val device = Device()
        var saved = true
        val chat = Conversation(this, device, device, onCorrectionsChanged = { saved = it })
        chat.setCorrections(false)
        assertFalse(saved)
        chat.edit("Hello")
        chat.send()
        advanceUntilIdle()
        chat.reset()
        chat.beginCall()
        device.stopListening()
        chat.record()
        runCurrent()
        chat.hangup()
        assertEquals(0, device.reviews)
        assertEquals(2, device.requests)
        assertEquals(2, device.speaks)
        chat.setCorrections(true)
        chat.edit("Hi")
        chat.send()
        advanceUntilIdle()
        assertEquals(1, device.reviews)
    }

    @Test fun disablingDuringReviewDropsPendingFeedbackButKeepsReply() = runTest {
        val device = Device()
        val pending = CompletableDeferred<List<PersonalCorrection>>()
        device.review = pending
        val chat = Conversation(this, device, device)
        chat.edit("I go yesterday")
        chat.send()
        runCurrent()
        chat.setCorrections(false)
        pending.complete(listOf(PersonalCorrection("go", "went", "Past")))
        advanceUntilIdle()
        assertTrue(chat.messages.single().corrections.isEmpty())
        assertEquals("Which movie?", chat.lastReply)
    }

    @Test fun cancelPendingAnswerRestoresDraftWithoutGhostMessage() = runTest {
        val device = Device()
        device.answerGate = CompletableDeferred()
        val chat = Conversation(this, device, device)
        chat.edit("Hello!")
        chat.send()
        runCurrent()
        chat.cancel()
        device.answerGate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(chat.messages.isEmpty())
        assertEquals("Hello!", chat.draft)
        assertEquals(0, device.speaks)
    }

    @Test fun backgroundCannotStartLateAudioOrLoseTypedMessage() = runTest {
        val device = Device()
        device.answerGate = CompletableDeferred()
        val chat = Conversation(this, device, device)
        chat.edit("Hello!")
        chat.send()
        runCurrent()
        chat.background()
        device.answerGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, device.speaks)
        assertEquals("Hello!", chat.draft)
    }

    @Test fun muteDuringTranscriptionStopsSubmission() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        device.finalGate = CompletableDeferred()
        device.stopListening()
        chat.beginCall()
        chat.record()
        runCurrent()
        assertEquals(Phase.Transcribing, chat.phase)
        chat.toggleMic()
        device.finalGate!!.complete(Unit)
        runCurrent()
        assertEquals(0, device.requests)
        chat.hangup()
    }

    @Test fun tooLongVoiceTurnOpensEditorAndDoesNotSubmit() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        device.recording.complete("a".repeat(501))
        chat.beginCall()
        chat.record()
        runCurrent()
        assertTrue(chat.muted && chat.mini)
        assertEquals(500, chat.draft.length)
        assertEquals(0, device.requests)
        chat.hangup()
    }

    @Test fun retryAfterFailedCallOpensEditorAndPreservesEarlierText() = runTest {
        val device = Device()
        device.answerGate = CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException()) }
        val chat = Conversation(this, device, device)
        chat.edit("Earlier")
        chat.beginCall()
        device.stopListening()
        chat.record()
        runCurrent()
        assertTrue(chat.mini && chat.muted)
        assertEquals("Earlier I saw a film.", chat.draft)
        chat.hangup()
    }

    @Test fun hintCannotSilentlyTruncateTheDraft() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.edit("a".repeat(498))
        chat.hint(HintLevel.Word, "выставка")
        runCurrent()
        chat.insertHint()
        assertEquals(498, chat.draft.length)
        assertNotNull(chat.error)
        assertTrue(chat.hintsOpen)
    }

    @Test fun wholePhraseReviewStillShowsWhatToCorrect() {
        val fix = PersonalCorrection("She go", "She goes", "После she добавляем -s.")
        val card = summarize(listOf(Message("She go", corrections = listOf(fix))))!!.cards.single()
        assertTrue(card.prompt.contains("She go"))
        assertTrue(card.accepts("She goes"))
    }

    @Test fun changingLookupClearsOldTranslationAndClosingClearsError() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.hint(HintLevel.Word, "выставка")
        runCurrent()
        assertEquals("exhibition", chat.hintText)
        chat.clearHint()
        assertEquals("", chat.hintText)
        chat.hint(HintLevel.Word, "unknown")
        runCurrent()
        assertNotNull(chat.error)
        chat.closeHints()
        assertNull(chat.error)
    }

    @Test fun draftDoesNotHideStopDuringTranslation() = runTest {
        val device = Device()
        val chat = Conversation(this, device, device)
        chat.messages.add(Message(answer = PersonalAnswer("Which movie?", emptyList())))
        chat.edit("My draft")
        device.translationGate = CompletableDeferred()
        chat.toggleTranslation(0)
        runCurrent()
        assertTrue(chat.showStop)
        chat.cancel()
        device.translationGate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(chat.showStop)
        assertEquals("My draft", chat.draft)
        assertNull(chat.messages.single().translation)
    }
}
