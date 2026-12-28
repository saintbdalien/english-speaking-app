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
): PracticeSession {
    require(account.isNotBlank())
    val driver = AndroidSqliteDriver(PracticeDatabase.Schema, context.applicationContext, "practice.db")
    return PracticeSession(driver, HttpClient(OkHttp) { configureClient(this) }, account, origin, accessToken)
}
