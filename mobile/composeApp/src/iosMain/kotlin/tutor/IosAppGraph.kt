package tutor

import tutor.data.iosSession
import tutor.platform.IosSecureTokenStore

internal fun iosAppGraph(
    origin: String,
    account: String,
    accessToken: suspend () -> String?,
) = AppGraph(iosSession(origin, account, accessToken), IosSecureTokenStore())
