@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package tutor.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import tutor.data.local.PracticeDatabase
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.domain.ReviewRepository
import tutor.model.Grade
import tutor.model.ReviewCard
import tutor.model.ReviewDeck
import kotlin.uuid.Uuid

/** The queue and the due list change in one SQLite write. No schedule is computed on the device. */
@Serializable
private data class Snapshot(
    val cards: List<ReviewCardDto> = emptyList(),
    val pending: List<GradeIntent> = emptyList(),
    val nextDue: String? = null,
    val changed: Boolean = false,
    val loaded: Boolean = false,
) {
    fun model(): ReviewDeck {
        val unsent = pending.mapTo(mutableSetOf()) { it.cardId }
        return ReviewDeck(
            cards.filterNot { it.id in unsent }.map { it.model() },
            pending.size,
            nextDue,
            changed,
            loaded,
        )
    }
}

internal class CachedReviews(
    private val api: ReviewApi,
    private val database: PracticeDatabase,
    private val account: String,
) : ReviewRepository {
    private val lock = Mutex()
    private val queries = database.reviewQueries
    private val active = MutableStateFlow(true)

    fun endSession() {
        active.value = false
    }

    private fun requireSession() {
        if (!active.value) throw CallFailure(AppError.Unauthorized)
    }

    private suspend fun command(operation: suspend (Snapshot) -> Snapshot): Outcome<ReviewDeck> =
        lock.withLock {
            try {
                requireSession()
                val cached = storage {
                    queries.snapshot(account).executeAsOneOrNull()?.let { conversationJson.decodeFromString<Snapshot>(it) }
                        ?: Snapshot()
                }
                val result = operation(cached)
                requireSession()
                Outcome.Ok(result.model())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: CallFailure) {
                Outcome.Err(failure.error)
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                Outcome.Err(AppError.Offline)
            } catch (_: IllegalArgumentException) {
                Outcome.Err(AppError.InvalidResponse)
            }
        }

    private suspend fun <T> storage(block: () -> T) = withContext(Dispatchers.IO) {
        try {
            currentCoroutineContext().ensureActive()
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: CallFailure) {
            throw failure
        } catch (_: Exception) {
            throw CallFailure(AppError.Storage)
        }
    }

    private suspend fun persist(snapshot: Snapshot): Snapshot = storage {
        val payload = conversationJson.encodeToString(snapshot)
        database.transaction {
            requireSession()
            queries.save(account, payload)
        }
        snapshot
    }

    override suspend fun cached() = command { it }

    override suspend fun refresh() = command { previous ->
        persist(previous.copy(cards = api.due(), loaded = true, changed = false))
    }

    override suspend fun submit(card: ReviewCard, grade: Grade) = command { previous ->
        if (previous.cards.none { it.model() == card } || previous.pending.any { it.cardId == card.id }) {
            reject("CARD_NOT_DUE")
        }
        val intent = GradeIntent(Uuid.random().toString(), card.id, grade.name.lowercase(), card.version)
        val queued = persist(previous.copy(pending = previous.pending + intent, changed = false))
        submitOnce(queued, intent)
    }

    override suspend fun retryPending() = command { previous ->
        var snapshot = previous
        for (intent in previous.pending) {
            snapshot = submitOnce(snapshot, intent)
        }
        snapshot
    }

    private suspend fun submitOnce(snapshot: Snapshot, intent: GradeIntent): Snapshot {
        requireSession()
        if (intent.conflict) return reconcile(snapshot, intent)
        val current = try {
            api.grade(intent)
        } catch (failure: CallFailure) {
            val code = (failure.error as? AppError.Permanent)?.code
            if (code != "STALE_CARD_VERSION" && code != "CARD_DISMISSED") throw failure
            // A failed refetch must not cause another POST, even after a process restart.
            val marked = intent.copy(conflict = true)
            val blocked = persist(snapshot.copy(pending = snapshot.pending.map { if (it == intent) marked else it }))
            return reconcile(blocked, marked)
        }
        return persist(snapshot.copy(
            cards = snapshot.cards.filterNot { it.id == current.id },
            pending = snapshot.pending - intent,
            nextDue = current.dueAt.takeIf { current.state == "active" },
        ))
    }

    private suspend fun reconcile(snapshot: Snapshot, intent: GradeIntent): Snapshot {
        val current = api.card(intent.cardId)
        val due = api.due()
        validResponse(due.none { it.id == current.id && it.version < current.version })
        return persist(snapshot.copy(
            cards = due,
            pending = snapshot.pending - intent,
            nextDue = null,
            changed = true,
        ))
    }
}
