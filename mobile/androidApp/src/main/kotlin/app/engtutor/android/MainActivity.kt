package app.engtutor.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import tutor.App

class MainActivity : ComponentActivity() {
    private val foreground = androidx.compose.runtime.mutableStateOf(false)
    private lateinit var speech: AndroidPersonalSpeech
    private lateinit var tutor: AndroidPersonalTutor

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = false
        val models = OfflineModels(this)
        speech = AndroidPersonalSpeech(this, models)
        tutor = AndroidPersonalTutor(models)
        val settings = getSharedPreferences("practice", MODE_PRIVATE)
        val corrections = settings.getBoolean("corrections", true)
        setContent {
            App(tutor, speech, foreground.value, corrections) { enabled ->
                settings.edit().putBoolean("corrections", enabled).apply()
            }
        }
    }

    override fun onDestroy() {
        speech.close()
        tutor.close()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        foreground.value = true
    }

    override fun onStop() {
        foreground.value = false
        speech.stop()
        super.onStop()
    }
}
