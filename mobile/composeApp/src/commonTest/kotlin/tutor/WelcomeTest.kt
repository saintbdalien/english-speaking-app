package tutor

import kotlin.test.Test
import kotlin.test.assertTrue
import tutor.platform.platformName

class WelcomeTest {
    @Test
    fun platformAdapterSuppliesAName() {
        assertTrue(platformName().isNotBlank())
    }
}
