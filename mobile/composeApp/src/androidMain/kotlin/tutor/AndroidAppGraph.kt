package tutor

import android.content.Context
import tutor.data.androidSession
import tutor.platform.AndroidAudioHost
import tutor.platform.AndroidSecureTokenStore

internal fun androidAppGraph(
    context: Context,
    origin: String,
    account: String,
    audioHost: AndroidAudioHost,
    accessToken: suspend () -> String?,
) = AppGraph(
    androidSession(context.applicationContext, origin, account, accessToken),
    AndroidSecureTokenStore(context.applicationContext),
    audioHost,
)
