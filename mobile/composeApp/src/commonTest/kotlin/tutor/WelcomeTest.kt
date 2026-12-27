package tutor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import tutor.platform.platformName

class WelcomeTest {
    @Test
    fun platformAdapterSuppliesAName() {
        assertTrue(platformName().isNotBlank())
    }

    @Test
    fun welcomeShowsCurrentPlatform() {
        assertEquals("Ready on Android", welcome("Android"))
        assertEquals("Ready on iOS", welcome("iOS"))
    }

    @Test
    fun welcomeHandlesMissingPlatformName() {
        assertEquals("Ready", welcome(" "))
    }
}
