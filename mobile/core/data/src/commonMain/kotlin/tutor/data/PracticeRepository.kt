package tutor.data

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOneOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tutor.data.local.PracticeDatabase
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.domain.PracticeProgressRepository
import tutor.model.PracticeProgress

internal class PracticeRepository(
    private val api: PracticeApi,
    database: PracticeDatabase,
    private val account: String,
) : PracticeProgressRepository {
    private val queries = database.practiceQueries
    private val mutex = Mutex()

    override fun observeToday() = queries.snapshot(account) { _, date, zone, confirmed, estimated, goal, turns ->
        PracticeProgress(date, zone, confirmed, estimated, goal, turns.toInt())
    }.asFlow().mapToOneOrNull(Dispatchers.IO)

    override suspend fun refreshToday(): Outcome<Unit> = mutex.withLock {
        when (val result = api.today()) {
            is Outcome.Err -> result
            is Outcome.Ok -> withContext(Dispatchers.IO) {
                val p = result.value
                try {
                    currentCoroutineContext().ensureActive()
                    queries.save(account, p.localDate, p.timezone, p.confirmedVoiceSeconds,
                        p.estimatedVoiceSeconds, p.goalVoiceSeconds, p.completedTextTurns.toLong())
                    Outcome.Ok(Unit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Outcome.Err(AppError.Storage)
                }
            }
        }
    }
}
