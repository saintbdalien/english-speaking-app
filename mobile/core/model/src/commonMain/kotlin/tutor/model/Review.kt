package tutor.model

data class ReviewCard(
    val id: String,
    val prompt: String,
    val answer: String,
    val explanation: String,
    val version: Long,
)

enum class Grade { AGAIN, HARD, GOOD, EASY }

/** A card with an unsent grade is hidden from the due queue, never rescheduled locally. */
data class ReviewDeck(
    val due: List<ReviewCard> = emptyList(),
    val pendingCount: Int = 0,
    val lastConfirmedDueUtc: String? = null,
    val changedElsewhere: Boolean = false,
    val loaded: Boolean = false,
)
