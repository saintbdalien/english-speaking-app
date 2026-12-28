package tutor

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.ui.tooling.preview.Preview
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.domain.PracticeProgressRepository
import tutor.model.PracticeProgress
import tutor.ui.TutorTheme

private class PreviewProgress(private val offline: Boolean = false) : PracticeProgressRepository {
    override fun observeToday() = flowOf(
        PracticeProgress("2026-03-07", "UTC", 285, 60, 600, 0)
    )

    override suspend fun refreshToday() =
        if (offline) Outcome.Err(AppError.Offline) else Outcome.Ok(Unit)
}

@Preview
@Composable
private fun ProgressPreview() {
    TutorTheme(darkMode = false) {
        Surface { Home(PreviewProgress()) {} }
    }
}

@Preview
@Composable
private fun OfflinePreview() {
    TutorTheme(darkMode = true) {
        Surface { Home(PreviewProgress(offline = true)) {} }
    }
}
