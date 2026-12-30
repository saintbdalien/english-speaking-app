package app.engtutor.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import tutor.App

class MainActivity : ComponentActivity() {
    private lateinit var speech: AndroidPersonalSpeech
    private lateinit var tutor: AndroidPersonalTutor

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = false
        val models = OfflineModels(this)
        speech = AndroidPersonalSpeech(this, models)
        tutor = AndroidPersonalTutor(models)
        setContent { App(tutor, speech) }
    }

    override fun onDestroy() {
        speech.close()
        tutor.close()
        super.onDestroy()
    }

    override fun onStop() {
        speech.stop()
        super.onStop()
    }
}
