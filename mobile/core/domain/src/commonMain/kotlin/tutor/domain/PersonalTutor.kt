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
    /** Prepares the local model. May download it once through the system service. */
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
        user.hasWholeFragment(original) && explanation.isNotEmpty()
    ) PersonalCorrection(original.take(200), corrected.take(200), explanation.take(400)) else null
    return PersonalAnswer(reply, correction)
}

private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

private fun String.hasWholeFragment(fragment: String): Boolean {
    val start = indexOf(fragment, ignoreCase = true)
    if (start < 0) return false
    val end = start + fragment.length
    return (start == 0 || !this[start - 1].isLetterOrDigit()) &&
        (end == length || !this[end].isLetterOrDigit())
}
