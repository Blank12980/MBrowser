package app.mbrowser

import android.content.Intent
import android.view.ViewGroup
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

@SmallTest
class BrowserStartupTest {
    @Test
    fun mainActivityRendersContent() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            instrumentation.waitForIdleSync()
            var hasContent = false
            instrumentation.runOnMainSync {
                hasContent = activity.findViewById<ViewGroup>(android.R.id.content).childCount > 0
            }
            assertTrue(hasContent)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
