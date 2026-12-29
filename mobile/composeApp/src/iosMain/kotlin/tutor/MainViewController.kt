@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package tutor

import androidx.compose.runtime.*
import androidx.compose.ui.window.ComposeUIViewController
import platform.Foundation.*
import platform.UIKit.*

fun mainViewController(): UIViewController = ComposeUIViewController {
    var consent by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        val center = NSNotificationCenter.defaultCenter
        val started = center.addObserverForName(UIApplicationDidBecomeActiveNotification, null,
            NSOperationQueue.mainQueue) { foreground = true }
        val stopped = center.addObserverForName(UIApplicationWillResignActiveNotification, null,
            NSOperationQueue.mainQueue) { foreground = false }
        onDispose { center.removeObserver(started); center.removeObserver(stopped) }
    }
    PilotApp(connect = { origin, account, token ->
        iosAppGraph(origin, account, { consent }) { token }
    }, consentChanged = { consent = it }, foreground = foreground, openSettings = {
        NSURL.URLWithString(UIApplicationOpenSettingsURLString)?.let {
            UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any?>(), null)
        }
    })
}
