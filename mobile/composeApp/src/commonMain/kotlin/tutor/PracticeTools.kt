package tutor

import tutor.domain.PersonalCorrection
import tutor.domain.findCorrectionRange

private val english = Regex("[A-Za-z]+(?:['’-][A-Za-z]+)*")
private val lookupRequest = Regex(
    """(?:^|[\s,.:!?])как\s+(?:будет|сказать)(?:\s+по[- ]английски)?[\s,:«“"]+([а-яё][а-яё -]{0,59})[»”"?.! ]*$""", RegexOption.IGNORE_CASE
)

internal fun requestedWord(text: String) = lookupRequest.find(text)?.groupValues?.get(1)?.trim()

internal enum class HintLevel(val label: String) {
    Word("Слово"), Start("Начало"), Answer("Ответ");

    fun reveal(answer: String): String {
        val words = english.findAll(answer).toList()
        if (words.isEmpty()) return answer
        return when (this) {
            Word -> words.maxBy { it.value.length }.value
            Start -> answer.take(words[(words.size - 2).coerceIn(0, 2)].range.last + 1)
            Answer -> answer
        }
    }
}

internal data class ReviewCard(val prompt: String, val fix: PersonalCorrection) {
    fun accepts(input: String): Boolean {
        fun normalize(text: String) = text.trim().trimEnd('.', '!', '?', ',').replace('’', '\'')
            .replace(Regex("\\s+"), " ").lowercase()
        return input.isNotBlank() && normalize(input) == normalize(fix.corrected)
    }
}

internal data class PracticeSummary(
    val duration: String?,
    val turns: Int,
    val words: Int,
    val cards: List<ReviewCard>,
)

internal fun summarize(messages: List<Message>, duration: String? = null): PracticeSummary? {
    val turns = messages.filter { it.user.isNotBlank() }
    if (turns.isEmpty()) return null
    val cards = turns.flatMap { m ->
        m.corrections.mapNotNull { fix ->
            val range = findCorrectionRange(m.user, fix.original) ?: return@mapNotNull null
            val gap = m.user.replaceRange(range, "___")
            ReviewCard(if (gap.any(Char::isLetterOrDigit)) gap else "Исправь «${m.user}» → ___", fix)
        }
    }.distinctBy { it.fix.original.lowercase() to it.fix.corrected.lowercase() }
    return PracticeSummary(duration, turns.size, turns.sumOf { english.findAll(it.user).count() }, cards)
}
