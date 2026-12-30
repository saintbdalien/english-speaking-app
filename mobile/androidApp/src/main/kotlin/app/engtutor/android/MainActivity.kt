package app.engtutor.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import tutor.App

class MainActivity : ComponentActivity() {
    private lateinit var speech: AndroidPersonalSpeech

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speech = AndroidPersonalSpeech(this)
        val tutor = AndroidPersonalTutor()
        setContent { App(tutor, speech) }
    }

    override fun onDestroy() {
        speech.close()
        super.onDestroy()
    }

    override fun onStop() {
        speech.stop()
        super.onStop()
    }
}
