package app.mbrowser.ui.theme

import android.app.Activity
import android.app.Application
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.ChromeScrollSensitivity
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.LocalLlmCapability
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ReaderTheme
import app.mbrowser.data.StorageCategoryId
import app.mbrowser.data.ThemePreference
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.translation.ComicSoundEffects
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationContentProfile
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationRetouch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UiLabelsAndThemeCoverageTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun allModelAndTranslationUiLabelResourcesResolveNonEmpty() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val resIds = buildList {
            AiModelRole.entries.forEach { add(it.labelRes()) }
            ThemePreference.entries.forEach { add(it.labelRes()) }
            ReaderTheme.entries.forEach { add(it.labelRes()) }
            ProxyProtocol.entries.forEach { add(it.labelRes()) }
            HomeBackgroundType.entries.forEach { add(it.labelRes()) }
            AiRoutingFeature.entries.forEach {
                add(it.titleRes())
                add(it.descriptionRes())
            }
            CameraLocationMode.entries.forEach { add(it.labelRes()) }
            ChromeRevealMode.entries.forEach {
                add(it.labelRes())
                add(it.shortLabelRes())
                add(it.subtitleRes())
            }
            ChromeScrollSensitivity.entries.forEach { add(it.labelRes()) }
            StorageCategoryId.entries.forEach {
                add(it.labelRes())
                add(it.detailRes())
            }
            LocalLlmCapability.entries.forEach { add(it.labelRes()) }
            TranslationMode.entries.forEach {
                add(it.labelRes())
                add(it.detailRes())
            }
            OcrEngineKind.entries.forEach {
                add(it.labelRes())
                add(it.descriptionRes())
            }
            TranslationPipelineMode.entries.forEach {
                add(it.labelRes())
                add(it.shortLabelRes())
                add(it.subtitleRes())
            }
            TranslationEngineKind.entries.forEach { add(it.labelRes()) }
            TranslationOcr.entries.forEach { add(it.labelRes()) }
            TranslationRetouch.entries.forEach { add(it.labelRes()) }
            TranslationComposition.entries.forEach { add(it.labelRes()) }
            ComicSoundEffects.entries.forEach { add(it.labelRes()) }
            TranslationContentProfile.entries.forEach { add(it.labelRes()) }
        }
        assertTrue(resIds.all { ctx.getString(it).isNotBlank() })
    }

    @Test
    fun allIconsBuildValid24DpViewportVectors() {
        val icons = listOf(
            MBrowserIcons.Back, MBrowserIcons.Forward, MBrowserIcons.Next, MBrowserIcons.Refresh,
            MBrowserIcons.Close, MBrowserIcons.Collapse, MBrowserIcons.Expand, MBrowserIcons.Stop,
            MBrowserIcons.More, MBrowserIcons.Tabs, MBrowserIcons.Search, MBrowserIcons.Site,
            MBrowserIcons.Agent, MBrowserIcons.Book, MBrowserIcons.Bookmark, MBrowserIcons.Globe,
            MBrowserIcons.Archive, MBrowserIcons.Download, MBrowserIcons.Settings, MBrowserIcons.Pencil,
            MBrowserIcons.Text, MBrowserIcons.Layout, MBrowserIcons.Image, MBrowserIcons.User,
            MBrowserIcons.Shield, MBrowserIcons.Route, MBrowserIcons.Warning, MBrowserIcons.Plus,
            MBrowserIcons.File, MBrowserIcons.Layers, MBrowserIcons.Mic, MBrowserIcons.Check,
            MBrowserIcons.Home, MBrowserIcons.History, MBrowserIcons.Speed, MBrowserIcons.Lang,
            MBrowserIcons.Share, MBrowserIcons.Key, MBrowserIcons.Help, MBrowserIcons.Send,
            MBrowserIcons.Private, MBrowserIcons.Copy, MBrowserIcons.Device, MBrowserIcons.Palette,
            MBrowserIcons.QrCode, MBrowserIcons.Camera, MBrowserIcons.FlashOn, MBrowserIcons.FlashOff,
            MBrowserIcons.FlashAuto, MBrowserIcons.SwitchCamera, MBrowserIcons.ChevronLeft, MBrowserIcons.Crop,
            MBrowserIcons.RotateLeft, MBrowserIcons.RotateRight, MBrowserIcons.FlipH, MBrowserIcons.FlipV,
            MBrowserIcons.Tune, MBrowserIcons.Brush, MBrowserIcons.Highlight, MBrowserIcons.Blur,
            MBrowserIcons.TextScan, MBrowserIcons.Undo, MBrowserIcons.Redo, MBrowserIcons.Table,
            MBrowserIcons.Code, MBrowserIcons.ZoomIn, MBrowserIcons.ZoomOut, MBrowserIcons.DarkInvert,
            MBrowserIcons.ArrowShape, MBrowserIcons.CircleShapeIcon, MBrowserIcons.RectShapeIcon, MBrowserIcons.Print,
            MBrowserIcons.Video, MBrowserIcons.Audio, MBrowserIcons.ExclamationCircle, MBrowserIcons.Fullscreen,
            MBrowserIcons.FullscreenExit, MBrowserIcons.Filter, MBrowserIcons.Trash, MBrowserIcons.Location,
            MBrowserIcons.Play, MBrowserIcons.Pause, MBrowserIcons.SkipNext, MBrowserIcons.SkipPrev,
            MBrowserIcons.Headphones, MBrowserIcons.Note,
        )
        assertEquals(86, icons.size)
        icons.forEach { vector ->
            assertEquals(24f, vector.viewportWidth, 0.01f)
            assertEquals(24f, vector.viewportHeight, 0.01f)
        }
    }

    @Test
    fun findActivityUnwrapsNestedContextWrappers() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        assertNull(ContextWrapper(ctx).findActivity())

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val wrapped = ContextWrapper(ContextWrapper(activity))
        assertEquals(activity, wrapped.findActivity())
    }

    @Test
    fun themePrimitivesAndChartPalettesRenderUnderAllPreferences() {
        var cardClicks = 0
        var backClicks = 0
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.DARK_HIGH_CONTRAST, accentColorHex = "#155B5D") {
                val c = MBrowserColors
                assertEquals(7, analyticsChartColors(c).size)
                assertNotNull(toneForeground(SemanticTone.NEUTRAL))
                assertNotNull(toneBackground(SemanticTone.POSITIVE))
                assertNotNull(toneForeground(SemanticTone.ERROR))
                assertNotNull(toneBackground(SemanticTone.WARNING))
                assertNotNull(toneForeground(SemanticTone.PRIVATE))
                assertNotNull(toneBackground(SemanticTone.PRIVATE))
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SubScreenTopBar(title = "Top", subtitle = "Sub", onBack = { backClicks += 1 }, trailing = { Text("End") })
                    MinimalSectionHeader(eyebrow = "Eye", title = "Heading", trailing = { MinimalBadge(text = "New") })
                    HairlineCard(onClick = { cardClicks += 1 }) { Text("CardBody") }
                }
            }
            MBrowserTheme(preference = ThemePreference.DARK) {
                assertEquals(7, analyticsChartColors(MBrowserColors).size)
            }
            MBrowserTheme(preference = ThemePreference.LIGHT_HIGH_CONTRAST) {
                assertEquals(7, analyticsChartColors(MBrowserColors).size)
            }
            MBrowserTheme(preference = ThemePreference.SYSTEM, accentColorHex = "not-hex") {
                assertEquals(7, analyticsChartColors(MBrowserColors).size)
            }
        }
        composeRule.onNodeWithText("CardBody").assertIsDisplayed().performClick()
        assertEquals(1, cardClicks)
        assertEquals(0, backClicks)
    }
}
