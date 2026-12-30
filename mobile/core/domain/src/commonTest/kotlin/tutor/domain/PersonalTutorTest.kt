package tutor.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PersonalTutorTest {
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
}
