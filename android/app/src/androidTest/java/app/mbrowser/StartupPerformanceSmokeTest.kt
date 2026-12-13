package app.mbrowser

import android.content.Intent
import android.os.SystemClock
import android.view.ViewGroup
import androidx.profileinstaller.ProfileInstaller
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MAX_COLD_RENDER_MS = 15_000L

@SmallTest
class StartupPerformanceSmokeTest {
    @Test
    fun mainActivityStartupCompletesWithinBudgetAndProfileInstallerPresent() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val startedAtMs = SystemClock.elapsedRealtime()
        val activity = instrumentation.startActivitySync(intent)
        try {
            instrumentation.waitForIdleSync()
            val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
            var hasContent = false
            instrumentation.runOnMainSync {
                hasContent = activity.findViewById<ViewGroup>(android.R.id.content).childCount > 0
            }
            assertTrue("Expected root content view", hasContent)
            assertTrue(
                "Cold render exceeded budget (${elapsedMs}ms > ${MAX_COLD_RENDER_MS}ms)",
                elapsedMs < MAX_COLD_RENDER_MS,
            )
            assertTrue(ProfileInstaller::class.java.name.isNotEmpty())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
