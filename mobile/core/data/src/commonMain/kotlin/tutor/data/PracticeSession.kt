package tutor.data

import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClient
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import tutor.data.local.PracticeDatabase
import tutor.domain.ConversationRepository
import tutor.domain.PracticeProgressRepository
import tutor.domain.ReviewRepository
import tutor.platform.LocalAudioStore
import kotlinx.coroutines.sync.Mutex

/** An authenticated session owns one client and one account-scoped connection. */
class PracticeSession internal constructor(
    private val driver: SqlDriver,
    private val http: HttpClient,
    account: String,
    origin: String,
    private val accessToken: suspend () -> String?,
) {
    private val origin = validatedOrigin(origin)
    private val account = cacheNamespace(this.origin, account)
    private val database = PracticeDatabase(driver)
    val progress: PracticeProgressRepository =
        PracticeRepository(PracticeApi(http, this.origin, accessToken), database, this.account)

    private val reviewStore = CachedReviews(ReviewApi(http, this.origin, accessToken), database, this.account)
    val reviews: ReviewRepository = reviewStore

    private val turnLock = Mutex()

    /** Pass a separate HTTPS origin only when storage is explicitly configured on another host. */
    fun conversation(store: LocalAudioStore, mediaOrigin: String = origin): ConversationRepository =
        TurnRepository(ConversationApi(http, origin, mediaOrigin, accessToken), database, account, store, turnLock)

    fun clearCache() {
        reviewStore.endSession()
        database.transaction {
            database.practiceQueries.clear(account)
            database.reviewQueries.purge(account)
            database.conversationQueries.purge(account)
        }
    }

    fun close() {
        reviewStore.endSession()
        http.close()
        driver.close()
    }
}

internal fun validatedOrigin(raw: String): String {
    val parsed = Url(raw)
    require(parsed.protocol == URLProtocol.HTTPS && parsed.host.isNotBlank())
    require(parsed.user == null && parsed.password == null && parsed.parameters.isEmpty() && parsed.fragment.isEmpty())
    require(parsed.encodedPath.isEmpty() || parsed.encodedPath == "/")
    return parsed.toString().trimEnd('/')
}

internal fun cacheNamespace(origin: String, account: String): String {
    require(account.isNotBlank())
    return "${origin.length}:$origin:$account"
}

internal fun openPracticeSession(
    origin: String,
    account: String,
    accessToken: suspend () -> String?,
    driverFactory: () -> SqlDriver,
    clientFactory: () -> HttpClient,
): PracticeSession {
    // Reject invalid credentials or storage scopes before opening native resources.
    val base = validatedOrigin(origin)
    require(account.isNotBlank())
    val driver = driverFactory()
    try {
        val client = clientFactory()
        try {
            return PracticeSession(driver, client, account, base, accessToken)
        } catch (failure: Throwable) {
            client.close()
            throw failure
        }
    } catch (failure: Throwable) {
        driver.close()
        throw failure
    }
}
