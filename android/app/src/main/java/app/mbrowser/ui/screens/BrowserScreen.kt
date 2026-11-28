package app.mbrowser.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.ReaderTheme
import app.mbrowser.data.TranslationMode
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val DockEnterEasing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

@Composable
fun BrowserScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onOpenMenu: () -> Unit,
    onOpenSiteInfo: () -> Unit,
    onOpenTranslator: () -> Unit,
    onOpenReaderSettings: () -> Unit,
) {
    val c = MBrowserColors
    val activeTab = state.activeTab
    val isOffline = activeTab.offlineEntryId != null ||
        activeTab.url.startsWith("offline://") ||
        activeTab.url.startsWith("archive://")
    val offlineItem = remember(activeTab.offlineEntryId, state.readingList) {
        activeTab.offlineEntryId?.let { id -> state.readingList.firstOrNull { it.id == id } }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Private session header banner when incognito is active on non-home view
            if (activeTab.incognito && !state.showNewTabHome) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(c.privateQuiet)
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Outlined.VisibilityOff, contentDescription = null, tint = c.privateInk, modifier = Modifier.size(16.dp))
                        Text("Инкогнито · cookies не сохраняются", style = MaterialTheme.typography.labelMedium, color = c.privateInk)
                    }
                    Text(
                        text = if (activeTab.incognitoProxyEnabled) "Прокси: вкл" else "Прокси: выкл",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.privateInk,
                        modifier = Modifier
                            .clip(MBrowserTokens.BadgeShape)
                            .border(1.dp, c.privateInk.copy(alpha = 0.4f), MBrowserTokens.BadgeShape)
                            .clickable { viewModel.toggleIncognitoProxy(activeTab.id) }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // Offline copy source ribbon separated cleanly from online navigation
            if (isOffline && !state.showNewTabHome && state.missingOfflineEntry == null && !activeTab.readerMode) {
                OfflineCopyHeaderStrip(
                    title = activeTab.title,
                    sourceUrl = offlineItem?.url ?: activeTab.url,
                    sizeKb = offlineItem?.offlineSizeKb,
                    onTranslateCopy = onOpenTranslator,
                    onAskAssistant = { viewModel.openAgentSheet() },
                    onOpenOriginal = {
                        offlineItem?.url?.takeIf { it.startsWith("http") }?.let { viewModel.navigateToInput(it) }
                    },
                )
            }

            // Main Viewport
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    state.missingOfflineEntry != null -> {
                        val missing = state.missingOfflineEntry
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(20.dp)
                                .widthIn(max = 560.dp)
                                .align(Alignment.Center),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            StatusBox(
                                title = "Файл офлайн-копии недоступен",
                                detail = "${missing.title}\nЛокальный файл не найден по пути: ${missing.offlineHtmlPath}",
                                tone = SemanticTone.WARNING,
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { viewModel.navigateToInput(missing.url) },
                                    shape = MBrowserTokens.ControlShape,
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("Открыть оригинал") }
                                OutlinedButton(
                                    onClick = {
                                        viewModel.clearMissingOfflineEntry()
                                        viewModel.selectLibraryTab(LibrarySubTab.READING_LIST)
                                        viewModel.navigateScreen(MBrowserScreen.LIBRARY)
                                    },
                                    shape = MBrowserTokens.ControlShape,
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("К списку офлайн") }
                            }
                        }
                    }

                    state.showNewTabHome && activeTab.incognito -> {
                        PrivateHomeSurface(
                            state = state,
                            viewModel = viewModel,
                            onOpenProxySettings = {
                                viewModel.selectPrivacyTab(1)
                                viewModel.navigateScreen(MBrowserScreen.PRIVACY)
                            },
                        )
                    }

                    state.showNewTabHome -> {
                        NewTabHomeSurface(state = state, viewModel = viewModel)
                    }

                    !activeTab.lastLoadError.isNullOrBlank() -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(20.dp)
                                .widthIn(max = 560.dp)
                                .align(Alignment.Center),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            StatusBox(
                                title = if (activeTab.lastErrorIsProxy) "Прокси недоступен" else "Ошибка загрузки страницы",
                                detail = activeTab.lastLoadError,
                                tone = if (activeTab.lastErrorIsProxy && activeTab.incognito) SemanticTone.PRIVATE else SemanticTone.ERROR,
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { viewModel.geckoEngine.reload(activeTab.id) },
                                    shape = MBrowserTokens.ControlShape,
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("Повторить") }
                                if (activeTab.lastErrorIsProxy || activeTab.incognito) {
                                    OutlinedButton(
                                        onClick = {
                                            viewModel.selectPrivacyTab(1)
                                            viewModel.navigateScreen(MBrowserScreen.PRIVACY)
                                        },
                                        shape = MBrowserTokens.ControlShape,
                                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                    ) { Text("Настройки прокси") }
                                }
                            }
                        }
                    }

                    activeTab.readerMode -> {
                        ReaderModeSurface(
                            state = state,
                            onExitReader = { viewModel.toggleReaderMode() },
                            onOpenSettings = onOpenReaderSettings,
                        )
                    }

                    activeTab.sleeping || activeTab.frozen -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(20.dp)
                                .widthIn(max = 520.dp)
                                .align(Alignment.Center),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            StatusBox(
                                title = if (activeTab.frozen) "Вкладка заморожена" else "Спящая вкладка",
                                detail = "${activeTab.title}\nПозиция чтения (${activeTab.scrollPositionY}px) сохранена. Скрипты и таймеры остановлены.",
                                tone = SemanticTone.NEUTRAL,
                            )
                            Spacer(Modifier.height(14.dp))
                            Button(
                                onClick = {
                                    if (activeTab.frozen) viewModel.toggleFreezeActiveTab()
                                    else viewModel.toggleSleepTab(activeTab.id)
                                },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) {
                                Text("Возобновить вкладку")
                            }
                        }
                    }

                    else -> {
                        val session = remember(activeTab.id, activeTab.desktopMode, activeTab.incognito) {
                            viewModel.geckoEngine.getOrCreateSession(activeTab, state.fingerprintConfig)
                        }
                        AndroidView(
                            factory = { ctx -> GeckoView(ctx) },
                            update = { gv ->
                                if (gv.session !== session) {
                                    gv.releaseSession()
                                    gv.setSession(session)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                // Contextual Text Selection Toolbar
                state.activeTextSelection?.let { sel ->
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        shape = MBrowserTokens.ControlShape,
                        color = c.surface,
                        shadowElevation = 4.dp,
                        border = androidx.compose.foundation.BorderStroke(1.dp, c.controlOutline),
                    ) {
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(
                                onClick = { viewModel.openPointTextTranslation(sel.text) },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) {
                                Icon(Icons.Outlined.Translate, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Перевести")
                            }
                            OutlinedButton(
                                onClick = { viewModel.attachQuoteToAgent(sel.text) },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) {
                                Text("В чат")
                            }
                            TextButton(
                                onClick = { viewModel.geckoEngine.copyActiveSelection() },
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Копировать") }
                            TextButton(
                                onClick = { viewModel.geckoEngine.selectAllActiveSelection() },
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Выбрать всё") }
                            if (sel.isEditable) {
                                TextButton(
                                    onClick = { viewModel.geckoEngine.pasteActiveSelection() },
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("Вставить") }
                            }
                            IconButton(
                                onClick = { viewModel.geckoEngine.clearActiveSelection() },
                                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                            ) {
                                Icon(Icons.Outlined.Close, contentDescription = "Снять выделение", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            // Bottom Browser Dock (DESIGN.md §5 & design-contract.md AS-004/005)
            AnimatedVisibility(
                visible = !state.chromeHidden,
                enter = slideInVertically(tween(220, easing = DockEnterEasing)) { it } + fadeIn(tween(180)),
                exit = slideOutVertically(tween(160)) { it } + fadeOut(tween(140)),
            ) {
                BottomBrowserDock(
                    state = state,
                    isOffline = isOffline,
                    onOpenAddressEditor = { viewModel.openAddressEditor() },
                    onOpenSiteInfo = onOpenSiteInfo,
                    onReloadOrStop = {
                        if (state.pageProgress in 1..99) viewModel.geckoEngine.stopLoading(activeTab.id)
                        else viewModel.geckoEngine.reload(activeTab.id)
                    },
                    onBack = {
                        if (activeTab.canGoBack) viewModel.geckoEngine.goBack(activeTab.id)
                        else if (!state.showNewTabHome) viewModel.openNewTabHome()
                    },
                    onForward = { viewModel.geckoEngine.goForward(activeTab.id) },
                    onOpenTabs = { viewModel.navigateScreen(MBrowserScreen.TABS) },
                    onOpenAgent = { viewModel.openAgentSheet() },
                    onOpenMenu = onOpenMenu,
                    onToggleTranslationOriginal = { viewModel.toggleActiveTabTranslationOriginal() },
                    onOpenTranslator = onOpenTranslator,
                    onHideTranslationBar = { viewModel.hideTranslationBar() },
                )
            }
        }

        // Restore Chrome floating pill shown ONLY when user scrolled down into immersive reading mode
        if (state.chromeHidden) {
            FilledTonalIconButton(
                onClick = { viewModel.restoreChrome() },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(14.dp)
                    .size(MBrowserTokens.TouchTarget)
                    .border(1.dp, c.controlOutline, MBrowserTokens.ControlShape),
                shape = MBrowserTokens.ControlShape,
            ) {
                Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = "Показать панель браузера")
            }
        }
    }
}

@Composable
private fun BottomBrowserDock(
    state: MBrowserUiState,
    isOffline: Boolean,
    onOpenAddressEditor: () -> Unit,
    onOpenSiteInfo: () -> Unit,
    onReloadOrStop: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onOpenTabs: () -> Unit,
    onOpenAgent: () -> Unit,
    onOpenMenu: () -> Unit,
    onToggleTranslationOriginal: () -> Unit,
    onOpenTranslator: () -> Unit,
    onHideTranslationBar: () -> Unit,
) {
    val c = MBrowserColors
    val tab = state.activeTab
    val showTranslationBar = !state.showNewTabHome &&
        tab.translationMode != TranslationMode.OFF &&
        !state.customization.translationBarHidden

    val hostLabel = remember(tab.url, state.showNewTabHome, isOffline) {
        when {
            state.showNewTabHome -> ""
            isOffline -> tab.title
            else -> runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surface)
    ) {
        HorizontalDivider(thickness = 1.dp, color = c.divider)

        // Collapsible Page Translation Bar
        if (showTranslationBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.accentQuiet)
                    .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Outlined.Translate, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
                Text(
                    text = if (tab.translationShowingOriginal) "Показан оригинал" else "Перевод на странице",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = onToggleTranslationOriginal,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) {
                    Text(if (tab.translationShowingOriginal) "Перевод" else "Оригинал", color = c.accent)
                }
                IconButton(onClick = onOpenTranslator, modifier = Modifier.size(MBrowserTokens.TouchTarget)) {
                    Icon(Icons.Outlined.Tune, contentDescription = "Параметры перевода", tint = c.ink)
                }
                IconButton(onClick = onHideTranslationBar, modifier = Modifier.size(MBrowserTokens.TouchTarget)) {
                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Свернуть плашку", tint = c.inkSecondary)
                }
            }
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }

        // Thin 4dp Loading Meter
        if (state.pageProgress in 1..99 && !state.showNewTabHome) {
            LinearProgressIndicator(
                progress = { state.pageProgress / 100f },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = c.accent,
                trackColor = c.divider,
            )
        }

        // Address Shell (48dp min height, 14dp radius)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .heightIn(min = MBrowserTokens.TouchTarget)
                .clip(MBrowserTokens.ControlShape)
                .background(if (tab.incognito) c.privateQuiet else c.surfaceQuiet)
                .border(1.dp, c.controlOutline, MBrowserTokens.ControlShape),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = if (state.showNewTabHome) onOpenAddressEditor else onOpenSiteInfo,
                modifier = Modifier.size(MBrowserTokens.TouchTarget),
            ) {
                Icon(
                    imageVector = when {
                        state.showNewTabHome -> Icons.Outlined.Search
                        tab.incognito -> Icons.Outlined.VisibilityOff
                        isOffline -> Icons.Outlined.Archive
                        tab.url.startsWith("http://") -> Icons.Outlined.WarningAmber
                        else -> Icons.Outlined.Lock
                    },
                    contentDescription = if (state.showNewTabHome) "Поиск" else "О сайте",
                    tint = when {
                        tab.incognito -> c.privateInk
                        tab.url.startsWith("http://") -> c.warning
                        else -> c.inkSecondary
                    },
                    modifier = Modifier.size(18.dp),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = MBrowserTokens.TouchTarget)
                    .clickable(onClick = onOpenAddressEditor),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = if (hostLabel.isBlank()) "Поиск или адрес" else hostLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (hostLabel.isBlank()) c.inkSecondary else c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!state.showNewTabHome && !isOffline) {
                val isLoading = state.pageProgress in 1..99
                IconButton(
                    onClick = onReloadOrStop,
                    modifier = Modifier.size(MBrowserTokens.TouchTarget),
                ) {
                    Icon(
                        imageVector = if (isLoading) Icons.Outlined.Close else Icons.Outlined.Refresh,
                        contentDescription = if (isLoading) "Остановить загрузку" else "Обновить страницу",
                        tint = c.ink,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // 5-action Dock Row (every item is 48x48dp min target)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val canNavigateBack = activeTabHasBack(state)
            IconButton(
                onClick = onBack,
                enabled = canNavigateBack,
                modifier = Modifier.size(MBrowserTokens.TouchTarget),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Назад",
                    tint = if (canNavigateBack) c.ink else c.inkSecondary.copy(alpha = 0.45f),
                )
            }

            IconButton(
                onClick = onForward,
                enabled = tab.canGoForward,
                modifier = Modifier.size(MBrowserTokens.TouchTarget),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                    contentDescription = "Вперёд",
                    tint = if (tab.canGoForward) c.ink else c.inkSecondary.copy(alpha = 0.45f),
                )
            }

            // Tab count badge (mono tabular numerals)
            Box(
                modifier = Modifier
                    .size(MBrowserTokens.TouchTarget)
                    .clip(MBrowserTokens.ControlShape)
                    .clickable(onClick = onOpenTabs),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .border(1.5.dp, c.ink, RoundedCornerShape(7.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${state.tabs.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.ink,
                    )
                }
            }

            IconButton(
                onClick = onOpenAgent,
                modifier = Modifier.size(MBrowserTokens.TouchTarget),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = "Ассистент",
                    tint = c.accent,
                )
            }

            IconButton(
                onClick = onOpenMenu,
                modifier = Modifier.size(MBrowserTokens.TouchTarget),
            ) {
                Icon(
                    imageVector = Icons.Outlined.MoreHoriz,
                    contentDescription = "Меню браузера",
                    tint = c.ink,
                )
            }
        }
    }
}

private fun activeTabHasBack(state: MBrowserUiState): Boolean =
    state.activeTab.canGoBack || !state.showNewTabHome

@Composable
private fun OfflineCopyHeaderStrip(
    title: String,
    sourceUrl: String,
    sizeKb: Int?,
    onTranslateCopy: () -> Unit,
    onAskAssistant: () -> Unit,
    onOpenOriginal: () -> Unit,
) {
    val c = MBrowserColors
    val domain = remember(sourceUrl) { runCatching { Uri.parse(sourceUrl).host.orEmpty() }.getOrDefault("").ifBlank { sourceUrl } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surfaceQuiet)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Локальная копия · $domain", style = MaterialTheme.typography.labelMedium, color = c.accent)
                Text(
                    text = listOfNotNull(title, sizeKb?.let { "$it КБ" }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StatusPill("Офлайн", SemanticTone.POSITIVE)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onTranslateCopy,
                shape = MBrowserTokens.ControlShape,
                modifier = Modifier.heightIn(min = 42.dp),
            ) { Text("Перевести копию") }
            OutlinedButton(
                onClick = onAskAssistant,
                shape = MBrowserTokens.ControlShape,
                modifier = Modifier.heightIn(min = 42.dp),
            ) { Text("В чат") }
            if (sourceUrl.startsWith("http")) {
                TextButton(
                    onClick = onOpenOriginal,
                    modifier = Modifier.heightIn(min = 42.dp),
                ) { Text("Открыть оригинал") }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
private fun PrivateHomeSurface(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onOpenProxySettings: () -> Unit,
) {
    val c = MBrowserColors
    val tab = state.activeTab
    val incogProxy = state.proxyProfiles.firstOrNull { it.id == state.incognitoDefaultProxyId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusPill("Инкогнито", SemanticTone.PRIVATE)
            TextButton(
                onClick = { viewModel.navigateScreen(MBrowserScreen.PROFILES) },
                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
            ) {
                Text(state.activeProfile.name)
            }
        }
        Text(
            text = "Приватный просмотр",
            style = MaterialTheme.typography.displaySmall,
            color = c.ink,
        )
        Text(
            text = "История, cookies и чаты этой сессии удаляются при закрытии всех вкладок инкогнито.",
            style = MaterialTheme.typography.bodyMedium,
            color = c.inkSecondary,
        )
        StatusBox(
            title = if (tab.incognitoProxyEnabled) {
                "Маршрут: ${incogProxy?.name ?: "SOCKS5"}"
            } else {
                "Прямой маршрут в приватной вкладке"
            },
            detail = if (incogProxy != null) "${incogProxy.protocol.label} · ${incogProxy.host}:${incogProxy.port}" else null,
            tone = SemanticTone.PRIVATE,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { viewModel.toggleIncognitoProxy(tab.id) },
                shape = MBrowserTokens.ControlShape,
                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
            ) {
                Text(if (tab.incognitoProxyEnabled) "Отключить прокси" else "Включить прокси")
            }
            TextButton(
                onClick = onOpenProxySettings,
                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
            ) {
                Text("Настройки прокси")
            }
        }
    }
}

@Composable
private fun NewTabHomeSurface(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val cust = state.customization
    val pinnedBookmarks = remember(state.bookmarks) { state.bookmarks.filter { it.pinnedOnNewTab } }

    val baseBgColor = when (cust.homeBackgroundType) {
        HomeBackgroundType.CUSTOM_COLOR -> parseHexColor(cust.homeBackgroundColorHex, c.canvas)
        else -> c.canvas
    }
    val bgBitmap = remember(cust.homeBackgroundType, cust.homeWallpaperPreset, cust.homeBackgroundImagePath) {
        if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE &&
            cust.homeWallpaperPreset == "Своё изображение" &&
            !cust.homeBackgroundImagePath.isNullOrBlank()
        ) {
            val f = File(cust.homeBackgroundImagePath)
            if (f.exists()) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
        } else null
    }
    val imageAlignment = when (cust.homeWallpaperPosition) {
        "Сверху" -> Alignment.TopCenter
        "Снизу" -> Alignment.BottomCenter
        else -> Alignment.Center
    }

    // Text panel colors (Home Panel settings from prototype.js)
    val panelHidden = cust.homeTextPanelStyle == "Скрыта"
    val panelAlpha = (cust.homeTextPanelOpacity.coerceIn(82, 100) / 100f)
    val panelBg = when (cust.homeTextPanelStyle) {
        "Светлая" -> Color(0xFFF7F6F1).copy(alpha = panelAlpha)
        "Тёмная" -> Color(0xFF171917).copy(alpha = panelAlpha)
        "Скрыта" -> Color.Transparent
        else -> c.canvas.copy(alpha = panelAlpha)
    }
    val panelInk = when (cust.homeTextPanelStyle) {
        "Светлая" -> Color(0xFF20251F)
        "Тёмная" -> Color(0xFFF3F2E9)
        else -> c.ink
    }
    val panelMuted = when (cust.homeTextPanelStyle) {
        "Светлая" -> Color(0xFF545D52)
        "Тёмная" -> Color(0xFFB9C2B5)
        else -> c.inkSecondary
    }

    Box(modifier = Modifier.fillMaxSize().background(baseBgColor)) {
        if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE) {
            if (bgBitmap != null) {
                Image(
                    bitmap = bgBitmap,
                    contentDescription = "Фон стартовой страницы",
                    contentScale = ContentScale.Crop,
                    alignment = imageAlignment,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BuiltInWallpaperCanvas(preset = cust.homeWallpaperPreset, isDark = c.isDark)
            }
            if (cust.homeBackgroundDimAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = cust.homeBackgroundDimAlpha.coerceIn(0f, 0.8f)))
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 20.dp),
            contentPadding = PaddingValues(vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // Brand mark + Profile pill
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(c.accent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("M", color = c.onAccent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Text("MBrowser", style = MaterialTheme.typography.titleMedium, color = panelInk)
                    }
                    Row(
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .clip(MBrowserTokens.ControlShape)
                            .background(c.surfaceQuiet)
                            .border(1.dp, c.divider, MBrowserTokens.ControlShape)
                            .clickable { viewModel.navigateScreen(MBrowserScreen.PROFILES) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Outlined.PersonOutline, contentDescription = null, modifier = Modifier.size(16.dp), tint = c.inkSecondary)
                        Text(state.activeProfile.name, style = MaterialTheme.typography.bodySmall, color = c.ink)
                    }
                }
            }

            // Editorial Title inside configurable text backdrop panel + Pencil setup shortcut (only before configured)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MBrowserTokens.ControlShape)
                        .background(panelBg)
                        .let { if (!panelHidden) it.padding(horizontal = 16.dp, vertical = 14.dp) else it }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Новая вкладка",
                            style = MaterialTheme.typography.displaySmall,
                            color = panelInk,
                            modifier = Modifier.weight(1f),
                        )
                        if (!cust.homeConfigured) {
                            IconButton(
                                onClick = { viewModel.navigateScreen(MBrowserScreen.HOME_SETTINGS) },
                                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = "Настроить стартовую",
                                    tint = panelInk,
                                )
                            }
                        }
                    }
                    if (cust.showHomeClockWidget) {
                        Spacer(Modifier.height(6.dp))
                        val nowText = remember {
                            SimpleDateFormat("HH:mm · EEEE, d MMMM", Locale("ru")).format(Date())
                        }
                        Text(nowText, style = MaterialTheme.typography.bodySmall, color = panelMuted)
                    }
                }
            }

            // 3-column hairline-divided Pinned Shortcuts Grid (AS-004: NO duplicate search input box)
            if (cust.showHomePinnedWidget && pinnedBookmarks.isNotEmpty()) {
                item {
                    val rows = pinnedBookmarks.take(6).chunked(3)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MBrowserTokens.ControlShape)
                            .background(if (panelHidden) c.surface.copy(alpha = 0.92f) else panelBg)
                            .border(1.dp, c.divider, MBrowserTokens.ControlShape)
                    ) {
                        rows.forEachIndexed { rIdx, chunk ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                chunk.forEachIndexed { idx, bm ->
                                    val domain = runCatching { Uri.parse(bm.url).host.orEmpty() }.getOrDefault("").ifBlank { bm.url }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 68.dp)
                                            .clickable { viewModel.navigateToInput(bm.url) }
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            text = bm.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = domain,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = c.inkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (idx < chunk.lastIndex) {
                                        VerticalDivider(modifier = Modifier.height(68.dp), thickness = 1.dp, color = c.divider)
                                    }
                                }
                            }
                            if (rIdx < rows.lastIndex) {
                                HorizontalDivider(thickness = 1.dp, color = c.divider)
                            }
                        }
                    }
                }
            }

            // "Продолжить чтение" card
            if (cust.showRecentOnNewTab) {
                val recentOffline = state.readingList.firstOrNull()
                val recentTab = state.tabs.firstOrNull { !it.incognito && it.url.startsWith("http") && it.id != state.activeTabId }
                if (recentOffline != null || recentTab != null) {
                    item {
                        SubheadTitle("Продолжить чтение")
                        if (recentOffline != null) {
                            RuleListRow(
                                title = recentOffline.title,
                                detail = "${runCatching { Uri.parse(recentOffline.url).host.orEmpty() }.getOrDefault("")} · прочитано ${recentOffline.savedScrollPct}%",
                                leadingIcon = Icons.Outlined.MenuBook,
                                onClick = { viewModel.openOfflineReadingItemInBrowser(recentOffline) },
                            )
                        } else if (recentTab != null) {
                            RuleListRow(
                                title = recentTab.title,
                                detail = recentTab.url,
                                leadingIcon = Icons.Outlined.History,
                                onClick = { viewModel.selectTab(recentTab.id) },
                            )
                        }
                    }
                }
            }

            // Optional Shield Row (disabled by default per DESIGN.md §9)
            if (cust.showShieldStatsOnNewTab) {
                item {
                    RuleListRow(
                        title = "Защита и маршрут",
                        detail = "Фильтров заблокировано: ${state.adBlockConfig.totalBlockedCount} · Прокси: ${state.proxyProfiles.firstOrNull { it.id == state.globalProxyId }?.name ?: "Прямой"}",
                        leadingIcon = Icons.Outlined.Shield,
                        onClick = { viewModel.navigateScreen(MBrowserScreen.PRIVACY) },
                    )
                }
            }
        }
    }
}

@Composable
fun BuiltInWallpaperCanvas(preset: String, isDark: Boolean) {
    val bgTop = if (isDark) Color(0xFF1A2220) else Color(0xFFDCEBE5)
    val bgBottom = if (isDark) Color(0xFF171917) else Color(0xFFF3EFE4)
    val lineColor = if (isDark) Color(0xFF426A63).copy(alpha = 0.45f) else Color(0xFF155B5D).copy(alpha = 0.25f)

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(bgTop)
    ) {
        drawRect(color = bgBottom, topLeft = Offset(0f, size.height * 0.45f))
        if (preset == "Контуры") {
            val steps = 6
            for (i in 1..steps) {
                val y = size.height * (0.18f + i * 0.11f)
                val path = Path().apply {
                    moveTo(0f, y)
                    cubicTo(
                        size.width * 0.3f, y - 48f * ((i % 2) * 2 - 1),
                        size.width * 0.65f, y + 52f * ((i % 2) * 2 - 1),
                        size.width, y - 16f
                    )
                }
                drawPath(path = path, color = lineColor, style = Stroke(width = 3f, cap = StrokeCap.Round))
            }
        } else {
            // "Берег" horizon ridges
            for (i in 0..3) {
                val base = size.height * (0.48f + i * 0.12f)
                val path = Path().apply {
                    moveTo(0f, size.height)
                    lineTo(0f, base)
                    quadraticBezierTo(size.width * 0.35f, base - 70f, size.width * 0.72f, base + 20f)
                    quadraticBezierTo(size.width * 0.88f, base + 45f, size.width, base - 15f)
                    lineTo(size.width, size.height)
                    close()
                }
                drawPath(path = path, color = lineColor.copy(alpha = (0.14f + i * 0.08f).coerceAtMost(0.45f)))
            }
        }
    }
}

@Composable
private fun ReaderModeSurface(
    state: MBrowserUiState,
    onExitReader: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val prefs = state.readerPreferences
    val bg = when (prefs.theme) {
        ReaderTheme.PAPER -> Color(0xFFFDFCF8)
        ReaderTheme.SEPIA -> Color(0xFFF4EBDB)
        ReaderTheme.SLATE -> Color(0xFF283135)
        ReaderTheme.INK -> Color(0xFF1C1F1B)
    }
    val fg = when (prefs.theme) {
        ReaderTheme.PAPER, ReaderTheme.SEPIA -> Color(0xFF20251F)
        ReaderTheme.SLATE, ReaderTheme.INK -> Color(0xFFF3F2E9)
    }
    val muted = fg.copy(alpha = 0.7f)
    val font = when (prefs.fontFamily) {
        "serif" -> FontFamily.Serif
        "mono" -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    val fontSize = if (prefs.compactText) (prefs.fontSizeSp - 2).coerceAtLeast(14) else prefs.fontSizeSp
    val maxWidth = if (prefs.narrowColumn) 380.dp else prefs.lineWidthDp.dp
    val article = state.readerArticle
    val title = article?.title?.takeIf { it.isNotBlank() } ?: state.activeTab.title
    val source = article?.url?.takeIf { it.isNotBlank() } ?: state.activeTab.url
    val blocks = article?.blocks ?: emptyList()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Режим чтения", style = MaterialTheme.typography.labelMedium, color = muted)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Вид чтения", color = fg) }
                    TextButton(
                        onClick = onExitReader,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Закрыть", color = fg) }
                }
            }
            Text(
                text = title,
                fontFamily = FontFamily.Serif,
                fontSize = 32.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Medium,
                color = fg,
            )
            Text(
                text = source,
                style = MaterialTheme.typography.labelMedium,
                color = muted,
            )
            HorizontalDivider(thickness = 1.dp, color = fg.copy(alpha = 0.18f))

            if (blocks.isEmpty()) {
                Text(
                    text = "Текст статьи не найден на текущей странице. Откройте страницу со статьёй или сохранённую офлайн-копию.",
                    fontFamily = font,
                    fontSize = fontSize.sp,
                    lineHeight = (fontSize * 1.55f).sp,
                    color = muted,
                )
            } else {
                blocks.forEach { para ->
                    Text(
                        text = para,
                        fontFamily = font,
                        fontSize = fontSize.sp,
                        lineHeight = (fontSize * 1.58f).sp,
                        color = fg,
                    )
                }
            }
        }
    }
}
