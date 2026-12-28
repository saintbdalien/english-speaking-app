package tutor

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.domain.PracticeProgressRepository

class ShellTest {
    @Test
    fun welcomeIsRemovedFromTheBackStack() {
        assertEquals(Screen.Home, Screen.Welcome.next)
        assertEquals(null, Screen.Home.back)
        assertEquals(Screen.Question, Screen.Home.next)
        assertEquals(Screen.Home, Screen.Question.back)
        assertEquals(Screen.Question, Screen.FollowUp.back)
        assertEquals(Screen.Home, Screen.Summary.back)
        assertEquals(Screen.Home, Screen.Summary.next)
    }

    @Test
    fun guestAndEmptyAccountCanPractice() = runTest {
        assertEquals(Daily.Empty, loadDaily(null))
        val repository = FakeProgress(Outcome.Ok(Unit))
        assertEquals(Daily.Empty, loadDaily(repository))
    }

    @Test
    fun retryReplacesOfflineMessageWithConfirmedSpeechOnly() = runTest {
        val repository = FakeProgress(Outcome.Err(AppError.Offline))
        assertEquals(Daily.Failed(AppError.Offline), loadDaily(repository))
        repository.result = Outcome.Ok(Unit)
        repository.snapshot = tutor.model.PracticeProgress("2026-03-07", "UTC", 90, 630, 600, 5)
        val ready = loadDaily(repository) as Daily.Available
        assertEquals(0.15f, ready.fraction)
        assertEquals("1:30", ready.spoken)
        assertEquals("10:00", ready.goal)
    }

    @Test
    fun cancellationIsNotDisplayedAsFailure() = runTest {
        val repository = object : PracticeProgressRepository {
            override fun observeToday() = flowOf(null)
            override suspend fun refreshToday(): Outcome<Unit> = throw kotlinx.coroutines.CancellationException()
        }
        assertFailsWith<kotlinx.coroutines.CancellationException> { loadDaily(repository) }
    }
}

internal class FakeProgress(var result: Outcome<Unit>) : PracticeProgressRepository {
    var snapshot: tutor.model.PracticeProgress? = null
    override fun observeToday() = flowOf(snapshot)
    override suspend fun refreshToday(): Outcome<Unit> = result
}
