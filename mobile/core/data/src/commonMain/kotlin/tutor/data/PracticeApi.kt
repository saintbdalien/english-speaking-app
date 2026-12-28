package tutor.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tutor.domain.AppError
import tutor.domain.Outcome
import tutor.model.PracticeProgress

@Serializable
internal data class ProgressDto(
    @SerialName("local_date") val localDate: String,
    val timezone: String,
    @SerialName("confirmed_voice_seconds") val confirmed: Long,
    @SerialName("estimated_voice_seconds") val estimated: Long,
    @SerialName("goal_voice_seconds") val goal: Long,
    @SerialName("completed_text_turns") val textTurns: Int,
) {
    fun toModel(): PracticeProgress {
        require(localDate.isNotBlank() && timezone.isNotBlank())
        require(confirmed >= 0 && estimated >= 0 && goal > 0 && textTurns >= 0)
        return PracticeProgress(localDate, timezone, confirmed, estimated, goal, textTurns)
    }
}

@Serializable
private data class ErrorEnvelope(val error: ApiError)

@Serializable
private data class ApiError(val code: String, val retryable: Boolean)

internal class PracticeApi(
    private val http: HttpClient,
    origin: String,
    private val accessToken: suspend () -> String?,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val endpoint = Url(origin).let {
        require(it.protocol == URLProtocol.HTTPS && it.host.isNotBlank())
        require(it.user == null && it.password == null && it.parameters.isEmpty())
        require((it.encodedPath.isEmpty() || it.encodedPath == "/") && it.fragment.isEmpty())
        origin.trimEnd('/') + "/v1/practice/today"
    }

    suspend fun today(): Outcome<PracticeProgress> {
        val token = accessToken()
        if (token.isNullOrBlank()) return Outcome.Err(AppError.Unauthorized)
        return try {
            val response = http.get(endpoint) { bearerAuth(token) }
            val status = response.status.value
            when (status) {
                200 -> Outcome.Ok(json.decodeFromString<ProgressDto>(response.bodyAsText()).toModel())
                401 -> Outcome.Err(AppError.Unauthorized)
                403 -> Outcome.Err(AppError.PermissionDenied)
                429 -> {
                    val body = response.bodyAsText()
                    val code = if (body.isBlank()) null else json.decodeFromString<ErrorEnvelope>(body).error.code
                    val seconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
                    val retryDelay = seconds?.takeIf { it in 0..Long.MAX_VALUE / 1000 }?.times(1000)
                    if (code == "USAGE_LIMITED") Outcome.Err(AppError.Permanent(code))
                    else Outcome.Err(AppError.RateLimited(retryDelay))
                }
                in 500..599 -> Outcome.Err(AppError.Retryable("HTTP_$status"))
                else -> {
                    val error = json.decodeFromString<ErrorEnvelope>(response.bodyAsText()).error
                    Outcome.Err(
                        if (error.retryable) AppError.Retryable(error.code)
                        else AppError.Permanent(error.code)
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            Outcome.Err(AppError.Offline)
        } catch (_: IllegalArgumentException) {
            Outcome.Err(AppError.InvalidResponse)
        }
    }
}

internal fun configureClient(client: io.ktor.client.HttpClientConfig<*>) {
    client.followRedirects = false
    client.install(HttpTimeout) { requestTimeoutMillis = 15_000 }
}
