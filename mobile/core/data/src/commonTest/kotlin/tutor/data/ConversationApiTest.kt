package tutor.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import kotlinx.coroutines.test.runTest
import tutor.domain.AppError
import tutor.model.SpeechConsent
import kotlin.test.*

internal const val SESSION = "00000000-0000-4000-8000-000000000011"
internal const val UPLOAD = "00000000-0000-4000-8000-000000000021"
internal const val TURN = "00000000-0000-4000-8000-000000000031"
internal const val POLICY = """{"policy_version":"pilot-1","accepted":true,"optional_analytics":false}"""
internal fun HttpRequestData.key() = checkNotNull(headers["Idempotency-Key"])
internal fun HttpRequestData.payload() = (body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
internal fun media(kind: String, id: String, expires: Int = 1) =
    "$ORIGIN/media/$kind/$SESSION/$id/$expires/" + "a".repeat(64)

internal fun destination(url: String = media("input", UPLOAD), id: String = UPLOAD) =
    """{"id":"$id","upload_url":"$url","method":"PUT","headers":{"Content-Type":"audio/wav"},"max_bytes":1920044}"""

internal fun sessionJson(key: String) =
    """{"id":"$SESSION","client_session_id":"$key","status":"active"}"""

internal fun turnJson(key: String, state: String = "queued", result: String = "null", error: String = "null") =
    """{"id":"$TURN","session_id":"$SESSION","client_turn_id":"$key","status":"$state","result":$result,"error":$error}"""

internal fun resultJson(url: String) = """{
    "user_text":"I go yesterday.", "reply_text":"Where did you go?", "user_speech_seconds":1.25,
    "speech_duration_quality":"estimated_voiced",
    "corrections":[{"original":"go","corrected":"went","explanation":"Use past simple."}],
    "audio":{"state":"ready","url":"$url"}
}"""

internal fun errorJson(code: String, retryable: Boolean = false) =
    """{"error":{"code":"$code","retryable":$retryable}}"""

class ConversationApiTest {
    @Test
    fun analyticsIsAlwaysExplicitlyDisabledAndReceiptIsRechecked() = runTest {
        var accepted = false
        val engine = MockEngine { request ->
            assertEquals("Bearer sample", request.headers[HttpHeaders.Authorization])
            when (request.url.encodedPath) {
                "/v1/consents/current" -> respond(POLICY.replace("true", accepted.toString()))
                "/v1/consents" -> {
                    assertEquals(SESSION, request.key())
                    assertEquals(POLICY, request.payload())
                    accepted = true
                    respond("""{"policy_version":"pilot-1","accepted_at":"2026-01-15T10:00:00Z"}""", HttpStatusCode.Created)
                }
                else -> fail("Unexpected route")
            }
        }
        HttpClient(engine) { configureClient(this) }.use { http ->
            val api = ConversationApi(http, ORIGIN, ORIGIN) { "sample" }
            assertEquals(SpeechConsent("pilot-1", false), api.consent())
            assertEquals(SpeechConsent("pilot-1", true), api.accept("pilot-1", SESSION))
        }
    }

    @Test
    fun errorsAreMappedWithoutLeakingMessages() = runTest {
        for ((status, code, expected) in listOf(
            Triple(401, "AUTH_REQUIRED", AppError.Unauthorized),
            Triple(403, "CONSENT_REQUIRED", AppError.PermissionDenied),
            Triple(409, "IDEMPOTENCY_CONFLICT", AppError.Permanent("IDEMPOTENCY_CONFLICT")),
            Triple(410, "UPLOAD_EXPIRED", AppError.Permanent("UPLOAD_EXPIRED")),
            Triple(429, "RATE_LIMITED", AppError.RateLimited(2000L)),
            Triple(429, "USAGE_LIMITED", AppError.Permanent("USAGE_LIMITED")),
            Triple(503, "BUSY", AppError.Retryable("HTTP_503")),
        )) {
            val engine = MockEngine {
                respond(errorJson(code), HttpStatusCode.fromValue(status), headersOf(HttpHeaders.RetryAfter, "2"))
            }
            HttpClient(engine) { configureClient(this) }.use { http ->
                val api = ConversationApi(http, ORIGIN, ORIGIN) { "sample" }
                assertEquals(expected, assertFailsWith<CallFailure> { api.consent() }.error)
            }
        }
    }

    @Test
    fun signedLinkCannotExfiltrateVoiceOrSession() = runTest {
        val engine = MockEngine { fail("Rejected before dispatch") }
        val link = media("input", UPLOAD)
        HttpClient(engine) { configureClient(this) }.use { http ->
            val api = ConversationApi(http, ORIGIN, ORIGIN) { error("No token for media") }
            for (url in listOf(
                link.replace("https:", "http:"),
                link.replace(ORIGIN, "https://foreign.example"),
                link.replace(UPLOAD, TURN),
                link.replace("/input/", "/output/"),
            )) {
                val dest = conversationJson.decodeFromString<DestinationDto>(destination(url))
                assertEquals(AppError.InvalidResponse,
                    assertFailsWith<CallFailure> { api.upload(dest, ByteArray(76)) }.error)
            }
        }
    }
}
