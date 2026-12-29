package tutor.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.json.*
import kotlin.test.*
import tutor.data.local.PracticeDatabase
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.model.Grade
import tutor.model.ReviewDeck

private const val CARD = "00000000-0000-4000-8000-000000000051"
private const val NEXT = "00000000-0000-4000-8000-000000000052"
private const val NEXT_DAY = "2026-01-16T10:03:00Z"

private fun card(id: String = CARD, version: Int = 1) = """{
    "id":"$id","front":"Yesterday I go","back":"Yesterday I went","explanation":"Use the past.",
    "due_at":"$NEXT_DAY","version":$version,"state":"active"
}"""

private fun page(vararg cards: String, cursor: String? = null) =
    """{"items":[${cards.joinToString()}],"next_cursor":${cursor?.let { "\"$it\"" } ?: "null"}}"""

private fun receipt(key: String) = """{
    "review_id":"00000000-0000-4000-8000-000000000061",
    "attempt_id":"$key","grade":"good","reviewed_at":"2026-01-15T10:03:00Z","card":${card(version = 2)}
}"""

private fun session(driver: JdbcSqliteDriver, engine: MockEngine, owner: String = "learner") =
    PracticeSession(driver, HttpClient(engine), owner, "https://tutor.example.test") { "test-session" }

private fun Outcome<ReviewDeck>.deck() = assertIs<Outcome.Ok<ReviewDeck>>(this).value

class ReviewRepositoryTest {
    @Test
    fun lostReceiptIsReplayedVerbatimAfterRestartAndLogoutPurgesDeck() = runTest {
        val file = File.createTempFile("reviews", ".db")
        val url = "jdbc:sqlite:${file.absolutePath}"
        val payloads = mutableListOf<String>()
        val keys = mutableListOf<String>()
        val engine = MockEngine { request ->
            assertEquals("Bearer test-session", request.headers[HttpHeaders.Authorization])
            when (request.url.encodedPath) {
                "/v1/reviews/due" -> {
                    when (request.url.parameters["cursor"]) {
                        null -> respond(page(card(), cursor = "first+page"))
                        "first+page" -> respond(page(card(), card(NEXT)))
                        else -> fail("Cursor was modified")
                    }
                }
                "/v1/cards/$CARD/reviews" -> {
                    val key = assertNotNull(request.headers["Idempotency-Key"])
                    val body = (request.body as TextContent).text
                    val json = Json.parseToJsonElement(body).jsonObject
                    assertEquals(key, json.getValue("attempt_id").jsonPrimitive.content)
                    assertEquals(1L, json.getValue("expected_version").jsonPrimitive.long)
                    assertEquals("good", json.getValue("grade").jsonPrimitive.content)
                    payloads.add(body)
                    keys.add(key)
                    if (keys.size == 1) throw IOException("reply lost")
                    respond(receipt(key), HttpStatusCode.Created)
                }
                else -> fail("Unexpected path")
            }
        }
        try {
            val driver = JdbcSqliteDriver(url)
            PracticeDatabase.Schema.create(driver)
            val first = session(driver, engine)
            val repo = first.reviews
            val due = repo.refresh().deck().due
            assertEquals(listOf(CARD, NEXT), due.map { it.id })
            assertEquals(Outcome.Err(AppError.Offline), repo.submit(due.first(), Grade.GOOD))
            assertEquals(1, repo.cached().deck().pendingCount)
            assertNull(repo.cached().deck().lastConfirmedDueUtc)
            assertIs<Outcome.Err>(repo.submit(due.first(), Grade.EASY))
            first.close()
            val other = session(JdbcSqliteDriver(url), engine, "different")
            assertEquals(ReviewDeck(), other.reviews.cached().deck())
            other.close()
            val resumed = session(JdbcSqliteDriver(url), engine)
            try {
                assertEquals(NEXT, resumed.reviews.cached().deck().due.single().id)
                val synced = resumed.reviews.retryPending().deck()
                assertEquals(0, synced.pendingCount)
                assertEquals(NEXT_DAY, synced.lastConfirmedDueUtc)
                resumed.reviews.retryPending()
                assertEquals(2, keys.size)
                assertEquals(keys.first(), keys.last())
                assertEquals(payloads.first(), payloads.last())
                resumed.clearCache()
                assertEquals(Outcome.Err(AppError.Unauthorized), resumed.reviews.cached())
            } finally {
                resumed.close()
            }
            val fresh = session(JdbcSqliteDriver(url), engine)
            try {
                assertEquals(ReviewDeck(), fresh.reviews.cached().deck())
            } finally {
                fresh.close()
            }
        } finally {
            file.delete()
            engine.close()
        }
    }

    @Test
    fun staleVersionRequiresRefetchAndANewExplicitGrade() = runTest {
        val keys = mutableListOf<String>()
        var fetches = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/reviews/due" -> respond(page(card(version = if (fetches == 0) 1 else 2)))
                "/v1/cards/$CARD/reviews" -> {
                    keys.add(assertNotNull(request.headers["Idempotency-Key"]))
                    if (keys.size == 1) {
                        respond("""{"error":{"code":"STALE_CARD_VERSION"}}""", HttpStatusCode.Conflict)
                    } else {
                        val body = (request.body as TextContent).text
                        assertEquals(2, Json.parseToJsonElement(body).jsonObject.getValue("expected_version").jsonPrimitive.int)
                        respond(receipt(keys.last()).replace("\"version\":2", "\"version\":3"), HttpStatusCode.Created)
                    }
                }
                "/v1/cards/$CARD" -> {
                    if (++fetches == 1) throw IOException("offline during refetch")
                    respond(card(version = 2))
                }
                else -> fail("Unexpected path")
            }
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PracticeDatabase.Schema.create(driver)
        val session = session(driver, engine)
        val repo = session.reviews
        try {
            val old = repo.refresh().deck().due.single()
            assertEquals(Outcome.Err(AppError.Offline), repo.submit(old, Grade.AGAIN))
            val fresh = repo.retryPending().deck()
            assertTrue(fresh.changedElsewhere)
            assertEquals(1, keys.size)
            assertEquals(2L, fresh.due.single().version)
            assertIs<Outcome.Err>(repo.submit(old, Grade.EASY))
            assertEquals(1, keys.size)
            assertTrue(repo.submit(fresh.due.single(), Grade.GOOD).deck().due.isEmpty())
            assertEquals(2, keys.distinct().size)
        } finally {
            session.close()
        }
    }

    @Test
    fun aPartialPageNeverOverwritesAnOfflineSnapshotAndOnlyCorrelatedReceiptsCount() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PracticeDatabase.Schema.create(driver)
        var pages = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/reviews/due" -> when (++pages) {
                    1 -> respond(page(card()))
                    2 -> respond(page(card(NEXT), cursor = "c1"))
                    else -> throw IOException("offline")
                }
                "/v1/cards/$CARD/reviews" -> {
                    respond(receipt(NEXT), HttpStatusCode.Created)
                }
                else -> fail("Unexpected path")
            }
        }
        val session = session(driver, engine)
        val repo = session.reviews
        try {
            val due = repo.refresh().deck().due.single()
            assertEquals(Outcome.Err(AppError.Offline), repo.refresh())
            assertEquals(due, repo.cached().deck().due.single())
            assertEquals(Outcome.Err(AppError.InvalidResponse), repo.submit(due, Grade.GOOD))
            val pending = repo.cached().deck()
            assertEquals(1, pending.pendingCount)
            assertNull(pending.lastConfirmedDueUtc)
            assertTrue(pending.due.isEmpty())
        } finally {
            session.close()
        }
    }

    @Test
    fun retryAfterDiskFailureDoesNotSendAnUnpersistedGrade() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PracticeDatabase.Schema.create(driver)
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            respond(page(card()))
        }
        val session = session(driver, engine)
        try {
            val repo = session.reviews
            val due = repo.refresh().deck().due.single()
            driver.execute(null, "PRAGMA query_only = ON", 0)
            assertEquals(Outcome.Err(AppError.Storage), repo.submit(due, Grade.HARD))
            assertEquals(due, repo.cached().deck().due.single())
            assertEquals(0, repo.retryPending().deck().pendingCount)
            assertEquals(1, engine.requestHistory.size)
        } finally {
            session.close()
        }
    }

    @Test
    fun lateRefreshCannotRestoreClearedAccount() = runTest {
        val received = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PracticeDatabase.Schema.create(driver)
        val engine = MockEngine {
            received.complete(Unit)
            proceed.await()
            respond(page(card()))
        }
        val session = session(driver, engine)
        try {
            val late = async { session.reviews.refresh() }
            received.await()
            session.clearCache()
            proceed.complete(Unit)
            assertEquals(Outcome.Err(AppError.Unauthorized), late.await())
            assertEquals(0L, driver.executeQuery(null, "SELECT count(*) FROM review_cache", { cursor ->
                cursor.next()
                app.cash.sqldelight.db.QueryResult.Value(cursor.getLong(0))
            }, 0).value)
        } finally {
            proceed.complete(Unit)
            session.close()
        }
    }
}
