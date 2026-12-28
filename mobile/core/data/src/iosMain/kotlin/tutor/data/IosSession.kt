package tutor.data

import app.cash.sqldelight.driver.native.NativeSqliteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import tutor.data.local.PracticeDatabase

fun iosSession(
    origin: String,
    account: String,
    accessToken: suspend () -> String?,
): PracticeSession {
    require(account.isNotBlank())
    val driver = NativeSqliteDriver(PracticeDatabase.Schema, "practice.db")
    return PracticeSession(driver, HttpClient(Darwin) { configureClient(this) }, account, origin, accessToken)
}
