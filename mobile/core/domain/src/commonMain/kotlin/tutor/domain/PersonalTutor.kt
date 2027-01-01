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
    /** All files are installed or already queued by the user. */
    suspend fun canResumePreparation(): Boolean = false
    suspend fun downloadProgress(): Float
    suspend fun translate(reply: String): String
    suspend fun lookup(russian: String): String
    suspend fun suggest(reply: String): String
    suspend fun review(user: String): List<PersonalCorrection>
    suspend fun answer(user: String, history: List<PersonalTurn>): PersonalAnswer
}

class MicrophoneDenied : Exception()

interface PersonalSpeech {
    suspend fun recognizeEnglish(autoFinish: Boolean, mixedLanguage: Boolean, onPreview: (String) -> Unit, onTranscribing: () -> Unit): String
    fun stopListening()
    /** Completes when playback ends, so the UI can follow the spoken response. */
    suspend fun speakEnglish(text: String): Boolean
    fun stop()
}

/** End a voice turn after 0.8 s of quiet, ignoring short clicks before speech. */
class SpeechPause {
    private var spoken = 0
    private var quiet = 0

    val hasSpeech get() = spoken >= 200

    fun update(meanAmplitude: Int, milliseconds: Int): Boolean {
        if (meanAmplitude > 350) {
            spoken += milliseconds
            quiet = 0
        } else quiet += milliseconds
        return hasSpeech && quiet >= 800
    }
}

private val cyrillic = Regex("[А-Яа-яЁё]")
private fun spokenForm(text: String) = text.lowercase().filter(Char::isLetterOrDigit)

private val extraSpeaker = Regex("""(?im)^[ \t]*(?:learner|user|assistant|tutor):[ \t]*""")
private val reasoning = Regex("""<\s*/?\s*think\b|thinking\s+process\s*:""", RegexOption.IGNORE_CASE)

/** Discard drafts before looking for JSON, since they may contain example answers. */
fun parsePersonalAnswer(user: String, output: String, allowPlain: Boolean = true): PersonalAnswer {
    val closing = output.lastIndexOf("</think>", ignoreCase = true)
    val final = (if (closing < 0) output else output.substring(closing + 8)).trim()
    require(final.isNotEmpty() && !reasoning.containsMatchIn(final))
    // Small models can continue the example dialogue beyond the requested turn.
    val spoken = final.removePrefix("Assistant:").removePrefix("Tutor:").trim()
    val turn = extraSpeaker.find(spoken)?.let { spoken.take(it.range.first).trimEnd() } ?: spoken
    require(turn.isNotBlank())
    val start = turn.indexOf('{')
    val end = turn.lastIndexOf('}')
    val body = if (start >= 0 && end > start) {
        runCatching { Json.parseToJsonElement(turn.substring(start, end + 1)) as? JsonObject }.getOrNull()
    } else null
    if (body == null) {
        require(allowPlain && start < 0 && end < 0 && !final.startsWith("```"))
        return PersonalAnswer(turn.take(800), emptyList())
    }
    val reply = body.string("reply").take(800).trim()
    require(reply.isNotEmpty())
    return PersonalAnswer(reply, parseCorrections(user, body))
}

fun parseReview(user: String, output: String): List<PersonalCorrection> {
    val json = output.trim().removePrefix("```json").removeSuffix("```").trim()
    if (reasoning.containsMatchIn(json)) return emptyList()
    val body = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return emptyList()
    return parseCorrections(user, body).map { it.narrowed(user) }
}

// Some models quote the whole sentence even for a single verb change.
private val reviewWord = Regex("""[\p{L}\p{N}]+(?:['’-][\p{L}\p{N}]+)*""")

private fun PersonalCorrection.narrowed(user: String): PersonalCorrection {
    val before = reviewWord.findAll(original).toList()
    val after = reviewWord.findAll(corrected).toList()
    var start = 0
    var left = before.lastIndex
    var right = after.lastIndex
    if (left < 0 || right < 0) return this
    while (start < minOf(left, right) && before[start].value.equals(after[start].value, true)) start++
    while (start < minOf(left, right) && before[left].value.equals(after[right].value, true)) {
        left--
        right--
    }
    val fragment = original.substring(before[start].range.first..before[left].range.last)
    val offset = findCorrectionRange(user, original)?.first ?: return this
    if (findCorrectionRange(user, fragment)?.first != offset + before[start].range.first) return this
    return copy(original = fragment, corrected = corrected.substring(after[start].range.first..after[right].range.last))
}

private fun parseCorrections(user: String, body: JsonObject): List<PersonalCorrection> {
    val candidates = (body["corrections"] as? JsonArray)?.mapNotNull { it as? JsonObject }
        ?: listOf(body) // Older local models may still return the single-correction shape.
    val used = mutableListOf<IntRange>()
    val corrections = candidates.take(5).mapNotNull { candidate ->
        val original = candidate.string("original").trim()
        val corrected = candidate.string("corrected").trim()
        val explanation = candidate.string("explanation").trim()
        val range = findCorrectionRange(user, original)
        if (range == null || original.length > 200 || corrected.length > 200 || spokenForm(corrected).isEmpty() || explanation.isEmpty() ||
            cyrillic.containsMatchIn(corrected) || spokenForm(original) == spokenForm(corrected) || used.any { range.first <= it.last && it.first <= range.last }
        ) null else {
            used += range
            PersonalCorrection(original.take(200), corrected.take(200), explanation.take(400))
        }
    }
    return corrections
}

private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)
    ?.takeIf { it.isString }?.contentOrNull?.takeUnless(reasoning::containsMatchIn).orEmpty()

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
