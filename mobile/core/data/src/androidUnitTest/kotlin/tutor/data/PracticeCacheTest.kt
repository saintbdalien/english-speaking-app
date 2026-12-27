package tutor.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import tutor.data.local.PracticeDatabase
import tutor.domain.AppError
import tutor.domain.Outcome

class PracticeCacheTest {
    @Test
    fun fixtureMatchesBackendOpenApi() {
        val spec = Json.parseToJsonElement(File("../../../backend/openapi.json").readText())
        val example = listOf("paths", "/v1/practice/today", "get", "responses", "200", "content",
            "application/json", "examples", "success", "value").fold(spec) { node, key ->
            node.jsonObject.getValue(key)
        }
        assertEquals(example, Json.parseToJsonElement(TODAY))
    }

    @Test
    fun cachedSnapshotSurvivesFailureAndStaysScopedToAccount() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PracticeDatabase.Schema.create(driver)
        val database = PracticeDatabase(driver)
        var requests = 0
        val engine = MockEngine {
            if (++requests == 1) respond(TODAY) else respond("", HttpStatusCode.ServiceUnavailable)
        }
        try {
            HttpClient(engine).use { client ->
                val api = PracticeApi(client, ORIGIN) { "session" }
                val repository = PracticeRepository(api, database, "a")
                assertNull(repository.observeToday().first())
                assertEquals(Outcome.Ok(Unit), repository.refreshToday())
                assertEquals(Outcome.Err(AppError.Retryable("HTTP_503")), repository.refreshToday())
                assertEquals(expected, PracticeRepository(api, database, "a").observeToday().first())
                assertNull(PracticeRepository(api, database, "b").observeToday().first())
                database.practiceQueries.clear("a")
                assertNull(repository.observeToday().first())
            }
        } finally {
            driver.close()
        }
    }
}
