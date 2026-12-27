package app.mbrowser.e2e

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import app.mbrowser.MainActivity
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserTestTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

@LargeTest
class ReaderAndLocalDocumentE2ETest {
    @get:Rule(order = 0)
    val clearStateRule = ClearBrowserStateRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var server: LocalLoopbackTestServer

    @Before
    fun setUp() {
        server = LocalLoopbackTestServer()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun readerModeExtractsLoopbackArticle() {
        composeRule.waitForBrowserReady()
        composeRule.navigateToUrl("${server.baseUrl}/article")
        composeRule.waitForTag(MBrowserTestTags.BOTTOM_DOCK)

        composeRule.openBrowserMenu()
        composeRule.onNodeWithText(e2eString(R.string.menu_reader_mode), useUnmergedTree = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForTag(MBrowserTestTags.READER_MODE_SURFACE, timeoutMillis = 20_000L)
        composeRule.onNodeWithTag(MBrowserTestTags.READER_MODE_SURFACE, useUnmergedTree = true).assertIsDisplayed()
        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.BOTTOM_DOCK)
    }

    @Test
    fun localTextDocumentOpensViaContentViewIntent() {
        composeRule.waitForBrowserReady()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sharedDir = File(context.cacheDir, "shared").apply { mkdirs() }
        val sampleFile = File(sharedDir, "e2e_sample_doc.txt")
        sampleFile.writeText(
            "MBrowser E2E Local Document\nParagraph one verifying offline FileProvider viewer pipeline.",
        )
        val activity = composeRule.activity
        val originalIntent = activity.intent
        try {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                sampleFile,
            )
            val viewIntent = Intent(Intent.ACTION_VIEW)
                .setClass(context, MainActivity::class.java)
                .setDataAndType(contentUri, "text/plain")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.runOnUiThread {
                activity.startActivity(viewIntent)
            }
            composeRule.waitForTag(MBrowserTestTags.LOCAL_DOCUMENT_SCREEN, timeoutMillis = 15_000L)
            composeRule.waitForText("MBrowser E2E Local Document", substring = true, timeoutMillis = 15_000L)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertEquals(Intent.ACTION_VIEW, activity.intent?.action)
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                activity.intent = originalIntent
            }
            sampleFile.delete()
        }
    }
}
