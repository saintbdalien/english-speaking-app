package tutor.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class PersonalTurn(val user: String, val reply: String)

data class PersonalCorrection(
    val original: String,
    val corrected: String,
    val explanation: String,
)

data class PersonalAnswer(
    val reply: String,
    val corrections: List<PersonalCorrection>,
) {
    val correction: PersonalCorrection? get() = corrections.firstOrNull()
}

interface PersonalTutor {
    /** Downloads the model once if needed, then prepares local inference. */
    suspend fun prepare(): Boolean
    /** A user-started transfer may still be running after the activity was recreated. */
    fun hasPendingPreparation(): Boolean = false
    suspend fun answer(user: String, history: List<PersonalTurn>): PersonalAnswer
}

interface PersonalSpeech {
    suspend fun recognizeEnglish(): String
    fun stopListening()
    /** Completes when playback ends, so the UI can follow the spoken response. */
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
        return PersonalAnswer(plain, emptyList())
    }
    val reply = body.string("reply").take(800).trim()
    require(reply.isNotEmpty())
    val candidates = (body["corrections"] as? JsonArray)?.mapNotNull { it as? JsonObject }
        ?: listOf(body) // Older local models may still return the single-correction shape.
    val used = mutableListOf<IntRange>()
    val corrections = candidates.take(5).mapNotNull { candidate ->
        val original = candidate.string("original").trim()
        val corrected = candidate.string("corrected").trim()
        val explanation = candidate.string("explanation").trim()
        val range = findCorrectionRange(user, original)
        if (range == null || corrected.isEmpty() || explanation.isEmpty() ||
            original.equals(corrected, ignoreCase = true) || used.any { range.first <= it.last && it.first <= range.last }
        ) null else {
            used += range
            PersonalCorrection(original.take(200), corrected.take(200), explanation.take(400))
        }
    }
    return PersonalAnswer(reply, corrections)
}

private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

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
