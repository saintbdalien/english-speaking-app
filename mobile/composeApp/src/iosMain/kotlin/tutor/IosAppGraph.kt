package tutor

import tutor.data.iosSession
import tutor.platform.IosAudioHost
import tutor.platform.IosSecureTokenStore

internal fun iosAppGraph(
    origin: String,
    account: String,
    hasConsent: () -> Boolean,
    accessToken: suspend () -> String?,
) = AppGraph(iosSession(origin, account, accessToken), IosSecureTokenStore(), IosAudioHost(hasConsent))
