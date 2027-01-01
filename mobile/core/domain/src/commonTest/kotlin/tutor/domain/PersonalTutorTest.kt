package tutor.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PersonalTutorTest {
    @Test fun plainHintsAndTranslationsDoNotRequireJson() {
        assertEquals("Yes, I did.", parsePersonalAnswer("Did you enjoy it?", "Yes, I did.").reply)
        assertEquals("Привет!", parsePersonalAnswer("Hi", "Привет!").reply)
        assertFailsWith<IllegalArgumentException> { parsePersonalAnswer("Hi", """{"reply":"broken""") }
    }

    @Test fun narrowsSentenceReviewToActualChangedWord() {
        val fix = parseReview("Yesterday I go to the cinema", """{"corrections":[{
            "original":"Yesterday I go to the cinema","corrected":"Yesterday I went to the cinema.",
            "explanation":"Past tense"}]}""").single()
        assertEquals("go", fix.original)
        assertEquals("went", fix.corrected)
    }

    @Test fun narrowingDoesNotMoveCorrectionToEarlierOccurrence() {
        val fix = parseReview("I go often but yesterday I go", """{"corrections":[{
            "original":"yesterday I go","corrected":"yesterday I went","explanation":"Past"}]}""").single()
        assertEquals("yesterday I go", fix.original)
    }

    @Test fun doesNotSpeakFabricatedDialogueAfterAnswer() {
        assertEquals("Hello!", parsePersonalAnswer("Hi", "Hello!\nLearner: Hi again").reply)
        assertEquals("Hello!", parsePersonalAnswer("Hi", "Hello!\n  User: Hi again").reply)
    }

    @Test fun rejectsPunctuationAsAReplacement() {
        kotlin.test.assertTrue(parseReview("I go", """{"corrections":[{"original":"go","corrected":"...","explanation":"test"}]}""").isEmpty())
    }

    @Test fun optionalReviewIsStrictAndRequiresGroundedCorrections() {
        assertEquals(emptyList(), parseReview("Hi", """{"corrections":["""))
        assertEquals(emptyList(), parseReview("Hi", "<think>draft"))
        val fixes = parseReview("I want хлеб", """{"corrections":[
            {"original":"хлеб","corrected":"bread","explanation":"Хлеб по-английски — bread."},
            {"original":"pizza","corrected":"cake","explanation":"Wrong context"}]}""")
        assertEquals("bread", fixes.single().corrected)
    }

    @Test fun rejectsCorrectionsIntoRussianAndPunctuationOnlyChanges() {
        val answer = parsePersonalAnswer("I'm fine today", """{"reply":"Good!","corrections":[
            {"original":"I'm fine","corrected":"Я в порядке","explanation":"Translation"},
            {"original":"today","corrected":"today.","explanation":"Full stop"}]}""")
        assertEquals(emptyList(), answer.corrections)
    }

    @Test fun recognizesEndOnlyAfterSpeechAndSustainedSilence() {
        val pause = SpeechPause()
        repeat(30) { assertEquals(false, pause.update(0, 100)) }
        repeat(5) { assertEquals(false, pause.update(1800, 100)) }
        repeat(6) { assertEquals(false, pause.update(30, 100)) }
        assertEquals(false, pause.update(1800, 100))
        repeat(7) { assertEquals(false, pause.update(30, 100)) }
        assertEquals(true, pause.update(30, 100))
    }

    @Test fun onlyUsesFinalAnswerAfterReasoning() {
        val answer = parsePersonalAnswer("Hi", """<think>{"reply":"draft"}</think>
            {"reply":"Hi! How are you?"}""")
        assertEquals("Hi! How are you?", answer.reply)
    }

    @Test fun ignoresGeneratedExtraTurnsAfterFinalAnswer() {
        val answer = parsePersonalAnswer("Hi", """{"reply":"How are you?","corrections":[]}
Learner: Great.
JSON: {"reply":"Good!"}""", allowPlain = false)
        assertEquals("How are you?", answer.reply)
    }

    @Test fun neverReturnsAnUnfinishedDraftForPlayback() {
        for (output in listOf(
            """<think>Thinking Process: {"reply":"draft"}""",
            """<think>draft</think>""",
            """{"reply":"truncated""",
            """{"reply":"<think>draft"}""",
            "Thinking Process: analyze the request",
        )) {
            assertFailsWith<IllegalArgumentException> { parsePersonalAnswer("Hi", output) }
        }
    }

    @Test fun locatesWholeMistakeForHighlighting() {
        assertEquals(10..13, findCorrectionRange("Yesterday I go to work.", "I go"))
        assertEquals(10..13, findCorrectionRange("I worked, I go home.", "I go"))
        assertNull(findCorrectionRange("I worked yesterday.", "work"))
    }

    @Test fun acceptsGroundedCorrection() {
        val answer = parsePersonalAnswer(
            "Yesterday I go to work.",
            """{"reply":"What did you do there?","original":"I go","corrected":"I went","explanation":"Use past tense."}""",
        )
        assertEquals("I went", answer.correction?.corrected)
    }

    @Test fun rejectsInventedCorrection() {
        val answer = parsePersonalAnswer(
            "I went to work.",
            """{"reply":"How was it?","original":"I go","corrected":"I went","explanation":"Past tense."}""",
        )
        assertNull(answer.correction)
    }

    @Test fun keepsPlainReplyWhenJsonFails() {
        assertFailsWith<IllegalArgumentException> {
            parsePersonalAnswer("Hello", "1. Analyze the request", allowPlain = false)
        }
        val answer = parsePersonalAnswer("Hello", "Hello! How are you?")
        assertEquals("Hello! How are you?", answer.reply)
        assertNull(answer.correction)
    }

    @Test fun rejectsSubstringCorrection() {
        val answer = parsePersonalAnswer(
            "I worked yesterday.",
            """{"reply":"What happened?","original":"work","corrected":"worked","explanation":"Past tense."}""",
        )
        assertNull(answer.correction)
    }

    @Test fun acceptsSeveralGroundedCorrectionsIncludingRussianPhrase() {
        val answer = parsePersonalAnswer(
            "Yesterday I go to работа.",
            """{"reply":"What did you do there?","corrections":[{"original":"I go","corrected":"I went","explanation":"Use the past tense."},{"original":"работа","corrected":"work","explanation":"Say work in English."}]}""",
        )
        assertEquals(listOf("I went", "work"), answer.corrections.map { it.corrected })
    }

    @Test fun ignoresInventedAndOverlappingCorrections() {
        val answer = parsePersonalAnswer(
            "I go home.",
            """{"reply":"Where do you live?","corrections":[{"original":"I go","corrected":"I went","explanation":"Past tense."},{"original":"go","corrected":"went","explanation":"Duplicate."},{"original":"school","corrected":"home","explanation":"Invented."}]}""",
        )
        assertEquals(1, answer.corrections.size)
    }

    @Test fun ignoresNonTextCorrectionFields() {
        val answer = parsePersonalAnswer(
            "I go home.",
            """{"reply":"Where is home?","corrections":[{"original":{"bad":"shape"},"corrected":"went","explanation":"Past tense."}]}""",
        )
        assertEquals(0, answer.corrections.size)
    }
}
