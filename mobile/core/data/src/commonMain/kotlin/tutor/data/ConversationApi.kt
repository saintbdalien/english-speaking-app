package tutor.data

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import tutor.domain.AppError
import tutor.model.SpeechConsent

internal class CallFailure(val error: AppError) : Exception()

internal fun reject(code: String): Nothing = throw CallFailure(AppError.Permanent(code))
internal fun validResponse(condition: Boolean) {
    if (!condition) throw CallFailure(AppError.InvalidResponse)
}

@Serializable
private data class ProblemEnvelope(val error: ProblemDto)

internal class ConversationApi(
    private val http: HttpClient,
    origin: String,
    mediaOrigin: String,
    private val accessToken: suspend () -> String?,
) {
    private val base = origin.trimEnd('/') + "/v1"
    private val storage = Url(mediaOrigin).also {
        require(it.protocol == URLProtocol.HTTPS && it.host.isNotBlank())
        require(it.user == null && it.password == null && it.parameters.isEmpty() && it.fragment.isEmpty())
        require(it.encodedPath.isEmpty() || it.encodedPath == "/")
    }

    private suspend fun checkStatus(response: HttpResponse) {
        val status = response.status.value
        when (status) {
            in 200..299 -> return
            401 -> throw CallFailure(AppError.Unauthorized)
            403 -> throw CallFailure(AppError.PermissionDenied)
            in 500..599 -> throw CallFailure(AppError.Retryable("HTTP_$status"))
            in 300..399 -> throw CallFailure(AppError.InvalidResponse)
        }
        val problem = response.bodyAsText()
        val error = runCatching {
            conversationJson.decodeFromString<ProblemEnvelope>(problem).error
        }.getOrNull()
        val code = error?.code?.takeIf { it.matches(Regex("[A-Z0-9_]{1,64}")) } ?: "HTTP_$status"
        val mapped = when {
            status == 429 && code != "USAGE_LIMITED" -> {
                val seconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
                AppError.RateLimited(seconds?.takeIf { it in 0..Long.MAX_VALUE / 1000 }?.times(1000))
            }
            error?.retryable == true -> AppError.Retryable(code)
            else -> AppError.Permanent(code)
        }
        throw CallFailure(mapped)
    }

    private suspend inline fun <reified T> call(
        path: String,
        key: String? = null,
        body: JsonObject? = null,
    ): T {
        val token = accessToken()
        if (token.isNullOrBlank()) throw CallFailure(AppError.Unauthorized)
        val response = http.request(base + path) {
            bearerAuth(token)
            if (key != null) {
                method = HttpMethod.Post
                header("Idempotency-Key", key)
            }
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
        }
        checkStatus(response)
        return conversationJson.decodeFromString<T>(response.bodyAsText())
    }

    suspend fun consent(): SpeechConsent {
        val state = call<ConsentDto>("/consents/current")
        validResponse(state.version.isNotBlank() && state.accepted != null)
        return SpeechConsent(state.version, state.accepted == true)
    }

    suspend fun accept(version: String, key: String): SpeechConsent {
        val receipt = call<ConsentDto>("/consents", key, buildJsonObject {
            put("policy_version", version)
            put("accepted", true)
            put("optional_analytics", false)
        })
        validResponse(receipt.version == version && !receipt.acceptedAt.isNullOrBlank())
        // A replayed receipt proves a past action only. Re-read the current policy.
        return consent()
    }

    suspend fun start(key: String): String {
        val session = call<SessionDto>("/sessions", key, buildJsonObject {
            put("client_session_id", key)
            put("mode", "free_conversation")
            put("topic", "daily_routine")
        })
        validResponse(session.clientId == key && session.id.matches(resourceId))
        if (session.status != "active") reject("SESSION_ENDED")
        return session.id
    }

    suspend fun destination(key: String, size: Long): DestinationDto {
        val target = call<DestinationDto>("/uploads", key, buildJsonObject {
            put("content_type", "audio/wav")
            put("size_bytes", size)
            put("purpose", "user_voice")
        })
        validResponse(target.method == "PUT" && size <= target.limit && target.id.matches(resourceId))
        validResponse(target.headers.size == 1 && target.headers.entries.single().let {
            it.key.equals("Content-Type", ignoreCase = true) && it.value == "audio/wav"
        })
        return target
    }

    private fun mediaUrl(raw: String, type: String, id: String): Url {
        val url = Url(raw)
        validResponse(url.protocol == URLProtocol.HTTPS && url.host == storage.host && url.port == storage.port)
        validResponse(url.user == null && url.password == null && url.fragment.isEmpty())
        val parts = url.encodedPath.split('/')
        validResponse(parts.size == 7 && parts[1] == "media" && parts[2] == type && parts[4] == id)
        validResponse(parts[3].matches(resourceId) && parts[5].toLongOrNull() != null && parts[6].matches(Regex("[a-f0-9]{64}")))
        return url
    }

    suspend fun upload(target: DestinationDto, wav: ByteArray) {
        // Never attach API headers to the private-media capability.
        val response = http.put(mediaUrl(target.url, "input", target.id)) {
            contentType(ContentType.parse("audio/wav"))
            setBody(wav)
        }
        checkStatus(response)
        validResponse(response.status.value == 204)
    }

    suspend fun submit(session: String, intent: Intent): RemoteTurn =
        call<RemoteTurn>("/sessions/$session/turns", intent.clientId, buildJsonObject {
            put("client_turn_id", intent.clientId)
            putJsonObject("input") {
                if (intent.text != null) {
                    put("kind", "text")
                    put("text", intent.text)
                } else {
                    put("kind", "voice")
                    put("audio_upload_id", checkNotNull(intent.uploadedId))
                }
            }
            put("request_tts", intent.requestTts)
        }).checkedFor(intent, session)

    suspend fun status(id: String) = call<RemoteTurn>("/turns/$id")

    suspend fun cancel(id: String, key: String) = call<RemoteTurn>("/turns/$id/cancel", key)

    @Serializable
    private data class History(val items: List<RemoteTurn>)

    suspend fun recent(session: String): List<RemoteTurn> = call<History>("/sessions/$session/turns").items

    suspend fun playback(url: String, id: String): ByteArray =
        http.prepareGet(mediaUrl(url, "output", id)).execute { response ->
            checkStatus(response)
            validResponse(response.contentType()?.withoutParameters()?.toString() == "audio/wav")
            val limit = 6_000_000L
            val length = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            validResponse(length == null || length in 44..limit)
            val bytes = response.bodyAsChannel().readRemaining(limit + 1).readByteArray()
            validResponse(bytes.size.toLong() in 44..limit && (length == null || length == bytes.size.toLong()))
            bytes
        }
}
