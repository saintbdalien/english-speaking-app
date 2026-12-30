package tutor.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

data class PersonalTurn(val user: String, val reply: String)

data class PersonalCorrection(
    val original: String,
    val corrected: String,
    val explanation: String,
)

data class PersonalAnswer(
    val reply: String,
    val correction: PersonalCorrection?,
)

interface PersonalTutor {
    /** Downloads the model once if needed, then prepares local inference. */
    suspend fun prepare(): Boolean
    suspend fun answer(user: String, history: List<PersonalTurn>): PersonalAnswer
}

interface PersonalSpeech {
    suspend fun recognizeEnglish(): String
    suspend fun speakEnglish(text: String): Boolean
    fun stop()
}

/** Treat model output as untrusted. Invalid corrections must not reach cards or UI. */
fun parsePersonalAnswer(user: String, output: String): PersonalAnswer {
    val start = output.indexOf('{')
    val end = output.lastIndexOf('}')
    val body = if (start >= 0 && end > start) {
        runCatching { Json.parseToJsonElement(output.substring(start, end + 1)) as? JsonObject }.getOrNull()
    } else null
    if (body == null) {
        val plain = output.trim().take(800)
        require(plain.isNotEmpty())
        return PersonalAnswer(plain, null)
    }
    val reply = body.string("reply").take(800).trim()
    require(reply.isNotEmpty())
    val original = body.string("original").trim()
    val corrected = body.string("corrected").trim()
    val explanation = body.string("explanation").trim()
    val correction = if (original.isNotEmpty() && corrected.isNotEmpty() &&
        !original.equals(corrected, ignoreCase = true) &&
        findCorrectionRange(user, original) != null && explanation.isNotEmpty()
    ) PersonalCorrection(original.take(200), corrected.take(200), explanation.take(400)) else null
    return PersonalAnswer(reply, correction)
}

private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

/** Range of a grounded mistake, inclusive, for displaying the learner's own text. */
fun findCorrectionRange(text: String, fragment: String): IntRange? {
    if (fragment.isBlank()) return null
    var start = text.indexOf(fragment, ignoreCase = true)
    while (start >= 0) {
        val end = start + fragment.length
        if ((start == 0 || !text[start - 1].isLetterOrDigit()) &&
            (end == text.length || !text[end].isLetterOrDigit())
        ) return start until end
        start = text.indexOf(fragment, startIndex = end, ignoreCase = true)
    }
    return null
}
