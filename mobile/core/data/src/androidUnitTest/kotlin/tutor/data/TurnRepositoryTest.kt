package tutor.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import tutor.data.local.PracticeDatabase
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.model.*
import tutor.platform.LocalAudioStore
import java.io.File
import kotlin.test.*

private class DraftStore : LocalAudioStore {
    val ref = LocalMediaRef(AudioBlobId("opaque-id"), "audio/wav", 100, 3244)
    var available = true
    var reads = 0
    override suspend fun exists(id: AudioBlobId) = available && id == ref.id
    override suspend fun remove(id: AudioBlobId) {
        assertEquals(ref.id, id)
        available = false
    }
    override suspend fun readBounded(id: AudioBlobId, maxBytes: Int): ByteArray {
        check(exists(id))
        assertEquals(ref.sizeBytes, maxBytes.toLong())
        reads++
        return ByteArray(maxBytes) { 11 }
    }
    override suspend fun clearExpired() = Unit
}

private fun session(db: JdbcSqliteDriver, engine: MockEngine, origin: String = ORIGIN, account: String = "learner") =
    PracticeSession(db, HttpClient(engine) { configureClient(this) }, account, origin) { "fixture" }

class TurnRepositoryTest {
    @Test
    fun lostPostResumesAcrossRestartAndRefreshesExpiredAudioWithoutBearer() = runTest {
        val dbFile = File.createTempFile("conversation", ".db")
        val mediaStore = DraftStore()
        val path = "jdbc:sqlite:" + dbFile.absolutePath
        val body = mutableListOf<String>()
        val keys = mutableListOf<String>()
        var polls = 0
        var playbackCalls = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/consents/current" -> respond(POLICY)
                "/v1/sessions" -> respond(sessionJson(request.key()), HttpStatusCode.Created)
                "/v1/sessions/$SESSION/turns" -> {
                    keys += request.key()
                    body += request.payload()
                    if (body.size == 1) throw IOException("reply lost")
                    respond(turnJson(keys.last()), HttpStatusCode.Accepted)
                }
                "/v1/turns/$TURN" -> {
                    polls++
                    val link = media("output", TURN, polls)
                    respond(turnJson(keys.last(), "completed", resultJson(link)))
                }
                else -> {
                    assertEquals(media("output", TURN, polls), request.url.toString())
                    assertNull(request.headers[HttpHeaders.Authorization])
                    if (++playbackCalls == 1) respond(errorJson("NOT_FOUND"), HttpStatusCode.NotFound)
                    else respond(ByteArray(80), headers = headersOf("Content-Type", "audio/wav"))
                }
            }
        }
        try {
            val driver = JdbcSqliteDriver(path)
            PracticeDatabase.Schema.create(driver)
            val first = session(driver, engine)
            val repo = first.conversation(mediaStore)
            val text = TurnInput.Text("I go yesterday.")
            val client = assertIs<Outcome.Ok<Turn>>(repo.enqueueTurn(text)).value.clientTurnId
            assertTrue(engine.requestHistory.isEmpty())
            assertEquals(TurnStatus.PENDING, repo.observeTurns().first().single().status)
            assertIs<Outcome.Err>(repo.enqueueTurn(text))
            assertEquals(Outcome.Err(AppError.Offline), repo.syncPending())
            first.close()

            val reopened = JdbcSqliteDriver(path)
            val next = session(reopened, engine)
            val resumed = next.conversation(mediaStore)
            try {
                assertEquals(client, resumed.observeTurns().first().single().clientTurnId)
                assertEquals(Outcome.Ok(Unit), resumed.syncPending())
                assertEquals(listOf(client, client), keys)
                assertEquals(body.first(), body.last())
                assertEquals(TurnStatus.QUEUED, resumed.observeTurns().first().single().status)
                assertEquals(Outcome.Ok(Unit), resumed.syncPending())
                val result = assertNotNull(resumed.observeTurns().first().single().result)
                assertEquals("went", result.corrections.single().corrected)
                assertEquals(1250L, result.durationMs)
                assertTrue(result.audioAvailable)
                assertEquals(80, assertIs<Outcome.Ok<ByteArray>>(resumed.replyAudio(client)).value.size)
                assertEquals(2, playbackCalls)
                assertEquals(3, polls)
                val journal = PracticeDatabase(reopened).conversationQueries
                    .state(cacheNamespace(ORIGIN, "learner")).executeAsOne()
                assertFalse("/media/" in journal)
                assertFalse("Bearer" in journal)
                next.clearCache()
                assertTrue(resumed.observeTurns().first().isEmpty())
            } finally {
                next.close()
            }
        } finally {
            dbFile.delete()
        }
    }

    @Test
    fun uploadExpiresThenPutIsAmbiguousThenTurnResponseIsLost() = runTest {
        val drafts = DraftStore()
        val uploadKeys = mutableListOf<String>()
        val submits = mutableListOf<String>()
        var puts = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/consents/current" -> respond(POLICY)
                "/v1/sessions" -> respond(sessionJson(request.key()))
                "/v1/uploads" -> {
                    uploadKeys += request.key()
                    if (uploadKeys.size == 1) respond(errorJson("UPLOAD_EXPIRED"), HttpStatusCode.Gone)
                    else respond(destination(media("input", UPLOAD, uploadKeys.size)))
                }
                "/v1/sessions/$SESSION/turns" -> {
                    submits += request.payload()
                    assertTrue(UPLOAD in request.payload())
                    if (submits.size == 1) throw IOException("submit unknown")
                    respond(turnJson(request.key()))
                }
                else -> {
                    assertEquals(HttpMethod.Put, request.method)
                    assertEquals(media("input", UPLOAD, uploadKeys.size), request.url.toString())
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertNull(request.headers["Idempotency-Key"])
                    assertEquals("audio/wav", request.body.contentType.toString())
                    assertEquals(3244, (request.body as OutgoingContent.ByteArrayContent).bytes().size)
                    if (++puts == 1) throw IOException("PUT outcome unknown")
                    respond("", HttpStatusCode.NoContent)
                }
            }
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PracticeDatabase.Schema.create(driver)
        val session = session(driver, engine)
        try {
            val repo = session.conversation(drafts)
            val media = TurnInput.Voice(drafts.ref)
            val clientId = assertIs<Outcome.Ok<Turn>>(repo.enqueueTurn(media)).value.clientTurnId
            assertEquals(Outcome.Err(AppError.Retryable("UPLOAD_EXPIRED")), repo.syncPending())
            assertEquals(Outcome.Err(AppError.Offline), repo.syncPending())
            assertEquals(Outcome.Err(AppError.Offline), repo.retryPending(clientId))
            assertTrue(drafts.available)
            assertEquals(Outcome.Ok(Unit), session.conversation(drafts).syncPending())
            assertFalse(drafts.available)
            assertNotEquals(uploadKeys[0], uploadKeys[1])
            assertEquals(uploadKeys[1], uploadKeys[2])
            assertEquals(2, puts)
            assertEquals(2, submits.size)
            assertEquals(submits.first(), submits.last())
            assertEquals(TurnStatus.QUEUED, repo.observeTurns().first().single().status)
        } finally {
            session.close()
        }
    }

    @Test
    fun lostCancellationIsDurableAndDoesNotSubmitAnotherTurn() = runTest {
        var client = ""
        val keys = mutableListOf<String>()
        val engine = MockEngine { r ->
            when (r.url.encodedPath) {
                "/v1/consents/current" -> respond(POLICY)
                "/v1/sessions" -> respond(sessionJson(r.key()))
                "/v1/sessions/$SESSION/turns" -> {
                    assertEquals(client, r.key())
                    respond(turnJson(client))
                }
                "/v1/turns/$TURN/cancel" -> {
                    keys += r.key()
                    if (keys.size == 1) throw IOException("offline")
                    respond(turnJson(client, "cancelled"))
                }
                else -> fail("Unexpected route")
            }
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PracticeDatabase.Schema.create(driver)
        val session = session(driver, engine)
        try {
            val repo = session.conversation(DraftStore())
            client = assertIs<Outcome.Ok<Turn>>(repo.enqueueTurn(TurnInput.Text("Hello"))).value.clientTurnId
            assertEquals(Outcome.Ok(Unit), repo.syncPending())
            assertEquals(Outcome.Err(AppError.Offline), repo.cancel(client))
            assertEquals(Outcome.Ok(Unit), session.conversation(DraftStore()).syncPending())
            assertEquals(2, keys.size)
            assertEquals(keys.first(), keys.last())
            assertEquals(TurnStatus.CANCELLED, repo.observeTurns().first().single().status)
        } finally {
            session.close()
        }
    }

    @Test
    fun accountAndOriginScopesSurviveV1MigrationAndLogout() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        driver.execute(null, "CREATE TABLE practice (account TEXT PRIMARY KEY NOT NULL)", 0)
        PracticeDatabase.Schema.migrate(driver, 1, PracticeDatabase.Schema.version)
        val db = PracticeDatabase(driver)
        val engine = MockEngine { fail("No HTTP for offline enqueue or cancel") }
        val store = DraftStore()
        val first = session(driver, engine)
        try {
            val repo = first.conversation(store)
            val draft = assertIs<Outcome.Ok<Turn>>(repo.enqueueTurn(TurnInput.Voice(store.ref))).value
            assertNull(db.conversationQueries.state(cacheNamespace(ORIGIN, "another")).executeAsOneOrNull())
            assertNull(db.conversationQueries.state(cacheNamespace("https://other.example", "learner")).executeAsOneOrNull())
            assertEquals(Outcome.Ok(Unit), repo.cancel(draft.clientTurnId))
            assertFalse(store.available)
            first.clearCache()
            assertTrue(repo.observeTurns().first().isEmpty())
        } finally {
            first.close()
        }
    }

    @Test
    fun invalidOriginRejectedBeforeOpeningResources() {
        var opened = false
        assertFailsWith<IllegalArgumentException> {
            openPracticeSession("http://server.invalid", "account", { null },
                { opened = true; error("driver") }, { opened = true; error("HTTP") })
        }
        assertFalse(opened)
    }
}
