package tutor

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import tutor.platform.AndroidAudioHost

/** Create before the Activity is STARTED so permission registration is lifecycle safe. */
class AndroidPilot(private val activity: ComponentActivity) {
    private var consent = false
    private val audio = AndroidAudioHost(activity) { consent }
    private var foreground by mutableStateOf(false)
    init {
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { foreground = true }
            override fun onStop(owner: LifecycleOwner) { foreground = false }
        })
    }

    @Composable
    fun Content() {
        PilotApp(connect = { origin, account, token ->
            androidAppGraph(activity, origin, account, audio) { token }
        }, disconnect = { activity.recreate() }, foreground = foreground, consentChanged = { consent = it }, openSettings = {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + activity.packageName)))
        })
    }
}
