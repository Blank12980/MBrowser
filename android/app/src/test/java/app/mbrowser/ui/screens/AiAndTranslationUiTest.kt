package app.mbrowser.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.translation.ModelTransferPhase
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.engine.translation.TranslationModelFile
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.rust.AgentToolEventDto
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.ArchiveProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AiAndTranslationUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun transferProgressAndModelDownloadCardsRenderAndDispatchClicks() {
        var openCatalogCount = 0
        var downloadBundleCount = 0
        var selectedPackId = ""
        val transfer = ModelTransferProgress(
            packageId = "opus-mt-en-ru",
            label = "MarianMT EN -> RU",
            phase = ModelTransferPhase.DOWNLOADING,
            downloadedBytes = 1024L * 1024L,
            totalBytes = 2L * 1024L * 1024L,
            currentFileName = "model.onnx",
            currentFileIndex = 1,
            totalFiles = 3,
            speedBytesPerSec = 512L * 1024L,
            etaSeconds = 2L,
        )
        val packs = listOf(
            TranslationModelPackage(
                id = "opus-mt-en-ru",
                runtime = "marian",
                source = "en",
                target = "ru",
                repository = "Helsinki-NLP/opus-mt-en-ru",
                revision = "main",
                licenseId = "Apache-2.0",
                files = listOf(TranslationModelFile("model.onnx", "https://example.test/m.onnx", 1024L * 1024L, "abc")),
            ),
        )

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ModelDownloadProgressCard(
                        transfer = transfer,
                        onPause = null,
                        onOpenCatalog = { openCatalogCount += 1 },
                    )
                    RecommendedCoreBundleBanner(
                        missingCount = 2,
                        totalCount = 3,
                        offlineOnly = false,
                        onDownload = { downloadBundleCount += 1 },
                    )
                    MarianPackPickerList(
                        packs = packs,
                        installedIds = setOf("opus-mt-en-ru"),
                        selectedId = selectedPackId,
                        includeFollowText = true,
                        followTextDetail = "Автовыбор",
                        onSelect = { selectedPackId = it },
                        onOpenModelCatalog = { openCatalogCount += 1 },
                    )
                    GoogleTranslationAttribution()
                    TransferProgress(
                        archive = ArchiveProgress(
                            id = "a1",
                            tabId = "t1",
                            profileId = "default",
                            title = "Example Page",
                            phase = "Снимок страницы",
                            progress = 0.5f,
                        ),
                        download = DownloadTaskEntry(
                            id = "d1",
                            filename = "guide.pdf",
                            sourceUrl = "https://example.org/guide.pdf",
                            localPath = "/tmp/guide.pdf",
                            downloadedBytes = 1024L,
                            totalBytes = 4096L,
                        ),
                        onDownloads = {},
                        modelTransfers = listOf(transfer),
                        onOpenTranslationModels = {},
                    )
                }
            }
        }

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithText(ctx.getString(R.string.tr_core_pack_btn)).performScrollTo().performClick()
        assertEquals(1, downloadBundleCount)

        composeRule.onNodeWithText(ctx.getString(R.string.tr_offline_catalog_btn)).performScrollTo().performClick()
        assertEquals(1, openCatalogCount)

        composeRule.onNodeWithText(packs.first().displayTitle).performScrollTo().performClick()
        assertEquals("opus-mt-en-ru", selectedPackId)
    }

    @Test
    fun markdownBlocksSyntaxAndAgentDetailsRenderInteractiveElements() {
        val sampleMd = """
            # Главный заголовок
            Обычный **жирный** и `код` с [ссылкой](https://example.org).

            - Первый пункт
            - [x] Выполненная задача

            | Ключ | Значение |
            | --- | --- |
            | Engine | Gecko |

            ```kotlin
            val answer = 42 // comment
            ```
        """.trimIndent()

        val parsed = parseMarkdownBlocks(sampleMd)
        assertTrue(parsed.any { it is MdBlock.Heading })
        assertTrue(parsed.any { it is MdBlock.Table })
        assertTrue(parsed.any { it is MdBlock.CodeBlock })
        assertEquals(16L, formatAttachmentBytes(16L).substringBefore(' ').toLong())

        var confirmed = false
        var showDialog by mutableStateOf(false)
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.DARK) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MarkdownContent(text = sampleMd, search = "Gecko")
                    AgentRunDetails(
                        reasoning = "Анализ DOM структуры страницы",
                        tokens = 128L,
                        tools = listOf(
                            AgentToolEventDto(
                                kind = "tool",
                                id = "tool-1",
                                name = "search_web",
                                state = "done",
                                text = "Запрос выполнен",
                            ),
                        ),
                    )
                    ChatAttachmentsBlock(
                        attachments = listOf(
                            AgentAttachment(
                                filename = "spec.txt",
                                localPath = "/tmp/spec.txt",
                                sizeBytes = 2048L,
                                isImage = false,
                            ),
                        ),
                        onOpenAttachment = {},
                    )
                }
                if (showDialog) {
                    AgentActionDialog(
                        title = "Опасное действие",
                        detail = "Подтвердите запуск инструмента",
                        onDismiss = {},
                        onConfirm = { confirmed = true },
                    )
                }
            }
        }

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithText("Главный заголовок").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("spec.txt").performScrollTo().assertIsDisplayed()
        showDialog = true
        composeRule.onNodeWithText(ctx.getString(R.string.common_confirm)).performClick()
        assertTrue(confirmed)
    }
}
