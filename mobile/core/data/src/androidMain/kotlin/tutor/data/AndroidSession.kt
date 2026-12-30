package tutor.data

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import tutor.data.local.PracticeDatabase

fun androidSession(
    context: Context,
    origin: String,
    account: String,
    accessToken: suspend () -> String?,
): PracticeSession = openPracticeSession(
    origin, account, accessToken,
    driverFactory = { AndroidSqliteDriver(PracticeDatabase.Schema, context.applicationContext, "practice.db") },
    clientFactory = { HttpClient(OkHttp) { configureClient(this) } },
)
