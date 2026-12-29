package tutor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.domain.ReviewRepository
import tutor.model.Grade
import tutor.model.ReviewCard
import tutor.model.ReviewDeck

private val firstCard = ReviewCard("a", "Yesterday I go", "Yesterday I went", "Use past simple.", 1)
private val secondCard = firstCard.copy(id = "b", prompt = "I has")
private val initial = ReviewDeck(listOf(firstCard, secondCard), loaded = true)

private class FakeReview : ReviewRepository {
    var cache = initial
    var refreshes = 0
    var submissions = 0
    var retries = 0
    var disconnected = false
    var accessDenied = false
    var accessCheck: CompletableDeferred<Unit>? = null
    val waitForGrade = CompletableDeferred<Unit>()

    override suspend fun cached() = Outcome.Ok(cache)

    override suspend fun refresh(): Outcome<ReviewDeck> {
        refreshes++
        accessCheck?.await()
        if (accessDenied) return Outcome.Err(AppError.Unauthorized)
        return if (disconnected) Outcome.Err(AppError.Offline) else cached()
    }

    override suspend fun submit(card: ReviewCard, grade: Grade): Outcome<ReviewDeck> {
        submissions++
        cache = cache.copy(due = listOf(secondCard), pendingCount = 1)
        waitForGrade.await()
        return Outcome.Err(AppError.Offline)
    }

    override suspend fun retryPending(): Outcome<ReviewDeck> {
        retries++
        cache = cache.copy(pendingCount = 0)
        return cached()
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReviewStateHolderTest {
    @Test
    fun gradeRequiresRevealAndIgnoresDoubleTapEvenWhenNextCardArrives() = runTest {
        val repo = FakeReview()
        val holder = ReviewStateHolder(repo, this)
        holder.dispatch(ReviewAction.Refresh)
        runCurrent()
        assertEquals(1, repo.refreshes)
        val reveal = ReviewAction.Reveal(firstCard)
        val grade = ReviewAction.Rate(firstCard, Grade.GOOD)
        holder.dispatch(grade)
        assertEquals(0, repo.submissions)
        holder.dispatch(reveal)
        holder.dispatch(grade)
        holder.dispatch(grade)
        runCurrent()
        assertEquals(1, repo.submissions)
        repo.waitForGrade.complete(Unit)
        runCurrent()
        assertEquals(1, holder.state.value.deck.pendingCount)
        assertEquals(AppError.Offline, holder.state.value.error)
        assertEquals(secondCard, holder.state.value.card)
        assertFalse(holder.state.value.revealed)
        holder.dispatch(reveal)
        holder.dispatch(grade)
        holder.dispatch(ReviewAction.Retry)
        holder.dispatch(ReviewAction.Retry)
        runCurrent()
        assertEquals(1, repo.submissions)
        assertEquals(1, repo.retries)
        assertEquals(0, holder.state.value.deck.pendingCount)
        holder.close()
    }

    @Test
    fun noCachedCardIsShownWhileAuthenticationMayBeRejected() = runTest {
        val check = CompletableDeferred<Unit>()
        val repo = FakeReview().apply { accessCheck = check; accessDenied = true }
        val holder = ReviewStateHolder(repo, this)
        runCurrent()
        assertTrue(holder.state.value.busy)
        assertTrue(holder.state.value.deck.due.isEmpty())
        check.complete(Unit)
        runCurrent()
        assertEquals(AppError.Unauthorized, holder.state.value.error)
        assertTrue(holder.state.value.deck.due.isEmpty())
        holder.close()
    }

    @Test
    fun selectingByIdHidesThePreviousAnswerAndIgnoresLateGrade() = runTest {
        val repo = FakeReview()
        val holder = ReviewStateHolder(repo, this)
        runCurrent()
        holder.dispatch(ReviewAction.Reveal(firstCard))
        holder.dispatch(ReviewAction.Select(secondCard))
        holder.dispatch(ReviewAction.Rate(firstCard, Grade.GOOD))
        assertEquals(secondCard, holder.state.value.card)
        assertFalse(holder.state.value.revealed)
        assertEquals(0, repo.submissions)
        holder.dispatch(ReviewAction.Reveal(secondCard))
        repo.accessDenied = true
        holder.dispatch(ReviewAction.Refresh)
        runCurrent()
        assertEquals(AppError.Unauthorized, holder.state.value.error)
        assertEquals(ReviewDeck(), holder.state.value.deck)
        holder.close()
    }

    @Test
    fun closingDuringSubmissionCancelsWorkAndHidesTheDeckImmediately() = runTest {
        val repo = FakeReview()
        val holder = ReviewStateHolder(repo, this)
        runCurrent()
        holder.dispatch(ReviewAction.Reveal(firstCard))
        holder.dispatch(ReviewAction.Rate(firstCard, Grade.HARD))
        runCurrent()
        assertTrue(holder.state.value.busy)
        holder.close()
        repo.waitForGrade.complete(Unit)
        runCurrent()
        assertEquals(ReviewUiState(), holder.state.value)
    }

    @Test
    fun offlineCacheIsReadableAndClearedOnRouteClose() = runTest {
        val repo = FakeReview().apply { disconnected = true }
        val holder = ReviewStateHolder(repo, this)
        runCurrent()
        assertEquals(firstCard, holder.state.value.card)
        assertEquals(AppError.Offline, holder.state.value.error)
        holder.dispatch(ReviewAction.Reveal(firstCard))
        assertTrue(holder.state.value.revealed)
        holder.close()
        assertTrue(holder.state.value.deck.due.isEmpty())
        holder.dispatch(ReviewAction.Refresh)
        runCurrent()
        assertEquals(1, repo.refreshes)
    }
}
