package tutor.data

import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClient
import tutor.data.local.PracticeDatabase
import tutor.domain.PracticeProgressRepository

/** An authenticated session owns one client and one account-scoped connection. */
class PracticeSession internal constructor(
    private val driver: SqlDriver,
    private val http: HttpClient,
    private val account: String,
    origin: String,
    accessToken: suspend () -> String?,
) {
    private val database = PracticeDatabase(driver)
    val progress: PracticeProgressRepository =
        PracticeRepository(PracticeApi(http, origin, accessToken), database, account)

    fun clearCache() {
        database.practiceQueries.clear(account)
    }

    fun close() {
        http.close()
        driver.close()
    }
}
