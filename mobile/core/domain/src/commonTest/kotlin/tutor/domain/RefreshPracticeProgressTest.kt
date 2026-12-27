package tutor.domain

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RefreshPracticeProgressTest {
    private class FakeProgress(var outcome: Outcome<Unit>) : PracticeProgressRepository {
        override fun observeToday() = flowOf(null)
        override suspend fun refreshToday() = outcome
    }

    @Test
    fun returnsRepositoryResultWithoutMaskingFailure() = runTest {
        val fake = FakeProgress(Outcome.Err(AppError.Offline))
        val refresh = RefreshPracticeProgress(fake)
        assertEquals(Outcome.Err(AppError.Offline), refresh())
        fake.outcome = Outcome.Ok(Unit)
        assertEquals(Outcome.Ok(Unit), refresh())
    }
}
