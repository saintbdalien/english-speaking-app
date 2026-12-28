package tutor.domain

import kotlinx.coroutines.flow.Flow
import tutor.model.PracticeProgress

sealed interface AppError {
    data object Offline : AppError
    data object Unauthorized : AppError
    data object PermissionDenied : AppError
    data object InvalidResponse : AppError
    data object Storage : AppError
    data class RateLimited(val retryAfterMs: Long?) : AppError
    data class Retryable(val code: String) : AppError
    data class Permanent(val code: String) : AppError
}

sealed interface Outcome<out T> {
    data class Ok<T>(val value: T) : Outcome<T>
    data class Err(val error: AppError) : Outcome<Nothing>
}

interface PracticeProgressRepository {
    /** Last server snapshot. Its local date may be stale while offline. */
    fun observeToday(): Flow<PracticeProgress?>
    suspend fun refreshToday(): Outcome<Unit>
}

class RefreshPracticeProgress(private val progress: PracticeProgressRepository) {
    suspend operator fun invoke(): Outcome<Unit> = progress.refreshToday()
}
