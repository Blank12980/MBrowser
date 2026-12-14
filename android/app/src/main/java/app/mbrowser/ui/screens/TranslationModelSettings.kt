@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.BuildConfig
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.MlKitTranslation
import app.mbrowser.engine.translation.ModelPackageCategory
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

@Composable
internal fun TranslationSettingsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val settings = state.translationSettings
    val visibleBar = !state.customization.translationBarHidden
    val scope = rememberCoroutineScope()
    val store = viewModel.translation.translationModels
    val packages = remember(store) {
        store.packages.filter {
            it.category != ModelPackageCategory.OFFLINE_AGENT && it.category != ModelPackageCategory.LOCAL_LLM
        }
    }

    val downloads by viewModel.translation.modelDownloads.collectAsStateWithLifecycle()
    val imports by viewModel.translation.modelImports.collectAsStateWithLifecycle()
    val transfers = downloads + imports
    val catalogRevision by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val catalogRequest by viewModel.downloads.modelCatalogOpenRequests.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var catalogFilter by rememberSaveable { mutableStateOf(ModelCatalogFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var importModelId by remember { mutableStateOf<String?>(null) }

    var installedIds by remember { mutableStateOf(emptySet<String>()) }
    var pendingIds by remember { mutableStateOf(emptySet<String>()) }
    var installedBytes by remember { mutableStateOf(0L) }
    var installedMlKitLangs by remember { mutableStateOf(emptySet<String>()) }
    var apiTestResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingApi by remember { mutableStateOf(false) }

    LaunchedEffect(catalogRequest) {
        if (catalogRequest != 0) {
            selectedTab = 2
            catalogFilter = ModelCatalogFilter.ALL
            searchQuery = ""
            viewModel.downloads.consumeModelCatalogOpenRequest(catalogRequest)
        }
    }

    LaunchedEffect(store, catalogRevision) {
        try {
            val (ids, bytes, pending) = withContext(Dispatchers.IO) {
                val installed = packages.filter(store::installed)
                Triple(
                    installed.mapTo(mutableSetOf()) { it.id },
                    installed.sumOf { it.bytes },
                    packages.filter(store::hasPendingDownload).mapTo(mutableSetOf()) { it.id },
                )
            }
            installedIds = ids
            installedBytes = bytes
            pendingIds = pending
            installedMlKitLangs = MlKitTranslation.installedLanguages()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            installedMlKitLangs = emptySet()
        }
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = importModelId
        importModelId = null
        if (uri != null && id != null) {
            viewModel.translation.importTranslationModelZip(id, uri)
        }
    }

    val engines = remember {
        TranslationEngineKind.entries.filter { BuildConfig.DEBUG || it != TranslationEngineKind.NLLB }
    }
    val sourceLanguageCodes = remember { listOf("") + MlKitTranslation.allSupportedLanguageCodes() }
    val activeLocale = LocalLocale.current.platformLocale
    val autoLabel = stringResource(R.string.fp_auto)
    val languageLabel: (String) -> String = remember(activeLocale, autoLabel) {
        { code ->
            if (code.isEmpty()) autoLabel
            else Locale.forLanguageTag(code)
                .getDisplayLanguage(activeLocale)
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(activeLocale) else it.toString() }
        }
    }
    val sourceLanguageOptions = remember(sourceLanguageCodes, languageLabel) {
        sourceLanguageCodes.map { code -> languageLabel(code) to code }
    }
    val selectedSourceLabel = remember(settings.sourceLanguage, languageLabel) { languageLabel(settings.sourceLanguage) }

    val q = searchQuery.trim()
    val filteredPackages = remember(packages, installedIds, catalogFilter, q) {
        if (catalogFilter == ModelCatalogFilter.ML_KIT) {
            emptyList()
        } else {
            packages.filter { pack ->
                val matchesCategory = when (catalogFilter) {
                    ModelCatalogFilter.ALL -> true
                    ModelCatalogFilter.INSTALLED -> pack.id in installedIds
                    ModelCatalogFilter.TRANSLATION -> pack.category == ModelPackageCategory.TRANSLATION
                    ModelCatalogFilter.SPEECH -> pack.category == ModelPackageCategory.SPEECH
                    ModelCatalogFilter.OCR_VISION -> pack.category !in setOf(ModelPackageCategory.TRANSLATION, ModelPackageCategory.SPEECH)
                    ModelCatalogFilter.ML_KIT -> false
                }
                val matchesQuery = q.isEmpty() ||
                    pack.displayTitle.contains(q, ignoreCase = true) ||
                    pack.subtitle.contains(q, ignoreCase = true) ||
                    pack.id.contains(q, ignoreCase = true)
                matchesCategory && matchesQuery
            }
        }
    }
    val filteredMlKitCodes = remember(sourceLanguageCodes, installedMlKitLangs, catalogFilter, q) {
        if (catalogFilter != ModelCatalogFilter.ALL && catalogFilter != ModelCatalogFilter.ML_KIT) {
            emptyList()
        } else {
            sourceLanguageCodes
                .filter { it.isNotEmpty() }
                .filter { code ->
                    q.isEmpty() ||
                        languageLabel(code).contains(q, ignoreCase = true) ||
                        code.contains(q, ignoreCase = true)
                }
                .sortedWith(
                    compareByDescending<String> { it == "en" || it in installedMlKitLangs }
                        .thenBy { languageLabel(it) },
                )
        }
    }

    val c = MBrowserColors
    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = if (selectedTab != 2 && transfers.isNotEmpty()) {
            {
                MBrowserTextButton(
                    label = stringResource(R.string.tr_downloads_count, transfers.size),
                    onClick = { selectedTab = 2 },
                )
            }
        } else null,
    ) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.TRANSLATION_SETTINGS_SCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = stringResource(R.string.screen_translation_settings),
                    lead = stringResource(R.string.tr_settings_lead),
                )
            }

            if (selectedTab != 2) {
                items(transfers.values.toList(), key = { "transfer-${it.packageId}" }) { transfer ->
                    ModelDownloadProgressCard(
                        transfer = transfer,
                        onPause = if (transfer.packageId.startsWith("mlkit:")) null
                        else ({ viewModel.translation.pauseModelTransfer(transfer.packageId) }),
                        onOpenCatalog = { selectedTab = 2 },
                    )
                }
            }

            item {
                ActionTabRow(
                    tabs = listOf(
                        stringResource(R.string.tr_tab_general),
                        stringResource(R.string.tr_tab_images),
                        stringResource(R.string.tr_tab_models_count, installedIds.size),
                    ),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                )
            }

            when (selectedTab) {
                0 -> translationMainTabItems(
                    state = state,
                    viewModel = viewModel,
                    settings = settings,
                    visibleBar = visibleBar,
                    installedModelsCount = installedIds.size,
                    installedMlKitCount = installedMlKitLangs.size,
                    engines = engines,
                    sourceLanguageOptions = sourceLanguageOptions,
                    selectedSourceLabel = selectedSourceLabel,
                    scope = scope,
                    testingApi = testingApi,
                    apiTestResult = apiTestResult,
                    onTestingApiChange = { testingApi = it },
                    onApiTestResult = { apiTestResult = it },
                    onOpenModelsTab = { selectedTab = 2 },
                )

                1 -> translationVisionOcrItems(settings = settings, viewModel = viewModel)

                2 -> translationModelCatalogItems(
                    store = store,
                    settings = settings,
                    installedIds = installedIds,
                    pendingIds = pendingIds,
                    installedBytes = installedBytes,
                    installedMlKitLangs = installedMlKitLangs,
                    transfers = transfers,
                    catalogFilter = catalogFilter,
                    onCatalogFilterChange = { catalogFilter = it },
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    filteredPackages = filteredPackages,
                    filteredMlKitCodes = filteredMlKitCodes,
                    languageLabel = languageLabel,
                    viewModel = viewModel,
                    c = c,
                    onRequestImportZip = { packId ->
                        importModelId = packId
                        zipPicker.launch(
                            arrayOf("application/zip", "application/octet-stream", "application/x-bzip2", "application/x-bzip")
                        )
                    },
                )
            }
        }
    }
}
