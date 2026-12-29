package tutor.domain

import tutor.model.Grade
import tutor.model.ReviewCard
import tutor.model.ReviewDeck

interface ReviewRepository {
    suspend fun cached(): Outcome<ReviewDeck>
    suspend fun refresh(): Outcome<ReviewDeck>

    /** Persist the new immutable intent before sending it. Never call this for a retry. */
    suspend fun submit(card: ReviewCard, grade: Grade): Outcome<ReviewDeck>

    /** Replay persisted attempts with their original grade, version and idempotency key. */
    suspend fun retryPending(): Outcome<ReviewDeck>
}
