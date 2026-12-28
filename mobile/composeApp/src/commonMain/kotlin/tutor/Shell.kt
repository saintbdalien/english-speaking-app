package tutor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.domain.PracticeProgressRepository
import tutor.domain.RefreshPracticeProgress
import tutor.model.PracticeProgress

internal enum class Screen {
    Welcome, Home, Question, FollowUp, Summary;

    val next: Screen get() = when (this) {
        Welcome, Summary -> Home
        Home -> Question
        Question -> FollowUp
        FollowUp -> Summary
    }

    val back: Screen? get() = when (this) {
        Welcome, Home -> null
        Question, Summary -> Home
        FollowUp -> Question
    }
}

internal sealed interface Daily {
    data object Loading : Daily
    data object Empty : Daily
    data class Failed(val error: AppError) : Daily

    data class Available(val progress: PracticeProgress) : Daily {
        val fraction: Float get() =
            (progress.confirmedVoiceSeconds.toFloat() / progress.goalVoiceSeconds).coerceIn(0f, 1f)
        val spoken: String get() = clock(progress.confirmedVoiceSeconds)
        val goal: String get() = clock(progress.goalVoiceSeconds)

        private fun clock(seconds: Long) =
            "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}

internal suspend fun loadDaily(repository: PracticeProgressRepository?): Daily {
    if (repository == null) return Daily.Empty
    return when (val result = RefreshPracticeProgress(repository)()) {
        is Outcome.Err -> Daily.Failed(result.error)
        is Outcome.Ok -> try {
            repository.observeToday().first()?.let { Daily.Available(it) } ?: Daily.Empty
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Daily.Failed(AppError.Storage)
        }
    }
}
