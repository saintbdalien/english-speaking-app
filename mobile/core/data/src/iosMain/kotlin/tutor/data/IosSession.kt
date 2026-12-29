package tutor.data

import app.cash.sqldelight.driver.native.NativeSqliteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import tutor.data.local.PracticeDatabase

fun iosSession(
    origin: String,
    account: String,
    accessToken: suspend () -> String?,
): PracticeSession = openPracticeSession(
    origin, account, accessToken,
    driverFactory = { NativeSqliteDriver(PracticeDatabase.Schema, "practice.db") },
    clientFactory = { HttpClient(Darwin) { configureClient(this) } },
)
