package tutor.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.model.PracticeProgress

internal const val ORIGIN = "https://api.example.test"
internal const val TODAY = """{
    "completed_text_turns":3, "confirmed_voice_seconds":120, "estimated_voice_seconds":58,
    "goal_voice_seconds":600, "local_date":"2026-01-15", "timezone":"Europe/Moscow"
}"""
internal val expected = PracticeProgress("2026-01-15", "Europe/Moscow", 120, 58, 600, 3)

class PracticeApiTest {
    @Test
    fun mapsProgressWithoutCountingTheRecordingProxyTwice() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("$ORIGIN/v1/practice/today", request.url.toString())
            assertEquals("Bearer session", request.headers[HttpHeaders.Authorization])
            respond(TODAY.dropLast(1) + """, "new_field":true}""")
        }
        HttpClient(engine) { configureClient(this) }.use { client ->
            val api = PracticeApi(client, ORIGIN) { "session" }
            assertEquals(Outcome.Ok(expected), api.today())
        }
    }

    @Test
    fun rejectsMissingTokenBeforeCallingEngine() = runTest {
        HttpClient(MockEngine { error("No request expected") }).use { client ->
            assertEquals(Outcome.Err(AppError.Unauthorized), PracticeApi(client, ORIGIN) { null }.today())
            assertFailsWith<IllegalArgumentException> { PracticeApi(client, "http://example.test") { null } }
        }
    }

    @Test
    fun mapsRateLimitAndPermanentErrors() = runTest {
        val engine = MockEngine {
            respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "3"))
        }
        HttpClient(engine).use { client ->
            assertEquals(Outcome.Err(AppError.RateLimited(3000)), PracticeApi(client, ORIGIN) { "session" }.today())
        }
        HttpClient(MockEngine {
            respond("""{"error":{"code":"VALIDATION_ERROR","retryable":false}}""", HttpStatusCode.BadRequest)
        }).use { client ->
            assertEquals(Outcome.Err(AppError.Permanent("VALIDATION_ERROR")), PracticeApi(client, ORIGIN) { "session" }.today())
        }
    }

    @Test
    fun usageLimitDoesNotScheduleAnotherAttempt() = runTest {
        val engine = MockEngine {
            respond("""{"error":{"code":"USAGE_LIMITED","retryable":false}}""", HttpStatusCode.TooManyRequests)
        }
        HttpClient(engine).use { client ->
            val api = PracticeApi(client, ORIGIN) { "session" }
            assertEquals(Outcome.Err(AppError.Permanent("USAGE_LIMITED")), api.today())
        }
    }

    @Test
    fun invalidResponseAndOfflineAreDistinct() = runTest {
        HttpClient(MockEngine { respond(TODAY.replace("120", "-1")) }).use { client ->
            assertEquals(Outcome.Err(AppError.InvalidResponse), PracticeApi(client, ORIGIN) { "session" }.today())
        }
        HttpClient(MockEngine { throw IOException("offline") }).use { client ->
            assertEquals(Outcome.Err(AppError.Offline), PracticeApi(client, ORIGIN) { "session" }.today())
        }
    }

    @Test
    fun cancellationPropagates() = runTest {
        HttpClient(MockEngine { throw CancellationException() }).use { client ->
            assertFailsWith<CancellationException> { PracticeApi(client, ORIGIN) { "session" }.today() }
        }
    }
}
