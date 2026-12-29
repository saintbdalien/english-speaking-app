package tutor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.domain.ReviewRepository
import tutor.model.Grade
import tutor.model.ReviewCard
import tutor.model.ReviewDeck

internal data class ReviewUiState(
    val deck: ReviewDeck = ReviewDeck(),
    val selectedId: String? = null,
    val revealed: Boolean = false,
    val busy: Boolean = false,
    val error: AppError? = null,
) {
    val card: ReviewCard? get() = deck.due.firstOrNull { it.id == selectedId } ?: deck.due.firstOrNull()
    val canGrade: Boolean get() = revealed && card != null && !busy
}

internal sealed interface ReviewAction {
    data class Select(val card: ReviewCard) : ReviewAction
    data class Reveal(val card: ReviewCard) : ReviewAction
    data class Rate(val card: ReviewCard, val grade: Grade) : ReviewAction
    data object Refresh : ReviewAction
    data object Retry : ReviewAction
}

/** One holder per authenticated review route, confined to its UI dispatcher. */
internal class ReviewStateHolder(
    private val repository: ReviewRepository,
    scope: CoroutineScope,
) {
    private val lifetime = SupervisorJob(scope.coroutineContext[Job])
    private val route = CoroutineScope(scope.coroutineContext + lifetime)
    private val ui = MutableStateFlow(ReviewUiState())
    val state = ui.asStateFlow()

    init {
        dispatch(ReviewAction.Refresh)
    }

    fun close() {
        lifetime.cancel()
        ui.value = ReviewUiState()
    }

    fun dispatch(action: ReviewAction) {
        val view = ui.value
        if (!lifetime.isActive || view.busy) return
        when (action) {
            is ReviewAction.Select -> {
                if (action.card in view.deck.due && action.card != view.card) {
                    ui.value = view.copy(selectedId = action.card.id, revealed = false)
                }
                return
            }
            is ReviewAction.Reveal -> {
                if (action.card == view.card) ui.value = view.copy(revealed = true)
                return
            }
            is ReviewAction.Rate -> if (!view.canGrade || action.card != view.card) return
            ReviewAction.Retry -> if (view.deck.pendingCount == 0) return
            ReviewAction.Refresh -> Unit
        }
        // Lock taps synchronously: the network coroutine may not run until the next frame.
        ui.value = view.copy(busy = true, revealed = false, error = null)
        route.launch {
            // Wait for the refresh outcome before reading offline data. An explicit
            // 401/403 must never briefly expose the previous session's cards.
            val result = when (action) {
                ReviewAction.Refresh -> repository.refresh()
                ReviewAction.Retry -> repository.retryPending()
                is ReviewAction.Rate -> repository.submit(action.card, action.grade)
                is ReviewAction.Reveal, is ReviewAction.Select -> return@launch
            }
            currentCoroutineContext().ensureActive()
            ui.value = when (result) {
                is Outcome.Ok -> ReviewUiState(deck = result.value)
                is Outcome.Err -> {
                    val denied = result.error == AppError.Unauthorized || result.error == AppError.PermissionDenied
                    val snapshot = if (denied) null else repository.cached()
                    currentCoroutineContext().ensureActive()
                    ReviewUiState(
                        deck = (snapshot as? Outcome.Ok)?.value ?: ReviewDeck(),
                        error = result.error,
                    )
                }
            }
        }
    }
}
