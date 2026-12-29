@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class, kotlin.time.ExperimentalTime::class)

package tutor.data

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import tutor.domain.AppError
import tutor.model.ReviewCard
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Serializable
internal data class ReviewCardDto(
    val id: String,
    val front: String,
    val back: String,
    val explanation: String,
    @SerialName("due_at") val dueAt: String,
    val version: Long,
    val state: String,
) {
    fun model(): ReviewCard {
        Uuid.parse(id)
        Instant.parse(dueAt)
        validResponse(state == "active" || state == "dismissed")
        validResponse(version > 0 && front.isNotBlank() && back.isNotBlank())
        return ReviewCard(id, front, back, explanation, version)
    }
}

@Serializable
private data class DuePage(val items: List<ReviewCardDto>, @SerialName("next_cursor") val cursor: String?)

@Serializable
private data class Receipt(
    @SerialName("attempt_id") val id: String,
    val grade: String,
    val card: ReviewCardDto,
)

@Serializable
internal data class GradeIntent(
    val id: String,
    val cardId: String,
    val grade: String,
    val version: Long,
    val conflict: Boolean = false,
)

internal class ReviewApi(
    private val client: HttpClient,
    origin: String,
    private val accessToken: suspend () -> String?,
) {
    private val base = validatedOrigin(origin) + "/v1"

    private suspend inline fun <reified T> request(
        path: String,
        cursor: String? = null,
        attempt: GradeIntent? = null,
    ): T {
        val token = accessToken()
        if (token.isNullOrBlank()) throw CallFailure(AppError.Unauthorized)
        val response = client.request(base + path) {
            bearerAuth(token)
            if (cursor != null) parameter("cursor", cursor)
            if (attempt != null) {
                method = HttpMethod.Post
                header("Idempotency-Key", attempt.id)
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject {
                    put("attempt_id", attempt.id)
                    put("grade", attempt.grade)
                    put("expected_version", attempt.version)
                }.toString())
            }
        }
        val status = response.status.value
        when (status) {
            if (attempt == null) 200 else 201 -> return conversationJson.decodeFromString(response.bodyAsText())
            401 -> throw CallFailure(AppError.Unauthorized)
            403 -> throw CallFailure(AppError.PermissionDenied)
            429 -> {
                val seconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
                throw CallFailure(AppError.RateLimited(seconds?.takeIf { it in 0..Long.MAX_VALUE / 1000 }?.times(1000)))
            }
            in 500..599 -> throw CallFailure(AppError.Retryable("HTTP_$status"))
            409 -> {
                val error = conversationJson.parseToJsonElement(response.bodyAsText()).jsonObject["error"]
                val code = error?.jsonObject?.get("code")?.jsonPrimitive?.content
                if (code == "STALE_CARD_VERSION" || code == "CARD_DISMISSED") reject(code)
                reject("REVIEW_CONFLICT")
            }
            else -> throw CallFailure(AppError.InvalidResponse)
        }
    }

    /** Publish only after every page succeeds, otherwise keep the previous offline snapshot. */
    suspend fun due(): List<ReviewCardDto> {
        val cards = mutableListOf<ReviewCardDto>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val page = request<DuePage>("/reviews/due?limit=100", cursor)
            validResponse(page.items.size <= 100)
            for (item in page.items) {
                item.model()
                validResponse(item.state == "active")
                cards.add(item)
            }
            cursor = page.cursor
            if (cursor != null) validResponse(cursor.length in 1..80 && cursors.add(cursor))
        } while (cursor != null)
        return cards.distinctBy { it.id }
    }

    suspend fun card(id: String): ReviewCardDto {
        val card = request<ReviewCardDto>("/cards/${Uuid.parse(id)}")
        validResponse(card.id == id)
        card.model()
        return card
    }

    suspend fun grade(attempt: GradeIntent): ReviewCardDto {
        val path = "/cards/${Uuid.parse(attempt.cardId)}/reviews"
        val receipt = request<Receipt>(path, attempt = attempt)
        validResponse(receipt.id == attempt.id && receipt.grade == attempt.grade)
        validResponse(receipt.card.id == attempt.cardId && receipt.card.version > attempt.version)
        receipt.card.model()
        return receipt.card.copy(dueAt = Instant.parse(receipt.card.dueAt).toString())
    }
}
