@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.engine.FlatWebChoiceRow
import app.mbrowser.engine.WebAllowPromptKind
import app.mbrowser.engine.WebChoiceType
import app.mbrowser.engine.WebDateTimeType
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.collectInitiallySelectedChoiceIds
import app.mbrowser.engine.countSelectableWebChoices
import app.mbrowser.engine.filterWebChoices
import app.mbrowser.engine.formatIsoDateTimeLocal
import app.mbrowser.engine.formatIsoMonth
import app.mbrowser.engine.formatIsoTime
import app.mbrowser.engine.formatIsoWeek
import app.mbrowser.engine.formatUtcMillisToIsoDate
import app.mbrowser.engine.isIsoWeekWithinBounds
import app.mbrowser.engine.isUtcDateWithinBounds
import app.mbrowser.engine.isYearMonthWithinBounds
import app.mbrowser.engine.isoWeekCountInYear
import app.mbrowser.engine.isoWeekDateRange
import app.mbrowser.engine.normalizeHexColor
import app.mbrowser.engine.parseIsoDateTimeLocal
import app.mbrowser.engine.parseIsoDateToUtcMillis
import app.mbrowser.engine.parseIsoMonth
import app.mbrowser.engine.parseIsoTime
import app.mbrowser.engine.parseIsoWeek
import app.mbrowser.ui.theme.AccentContrastValidator
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.MinimalSegmentedTabs
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.IsoFields
import java.util.Locale

@Composable
fun WebPromptHost(
    promptFlow: StateFlow<WebPromptRequest?>,
    onClearPrompt: (String) -> Unit,
) {
    val prompt by promptFlow.collectAsStateWithLifecycle()
    when (val req = prompt) {
        null -> Unit
        is WebPromptRequest.Choice -> WebChoicePromptSheet(req, onClearPrompt)
        is WebPromptRequest.DateTime -> WebDateTimePromptSheet(req, onClearPrompt)
        is WebPromptRequest.Color -> WebColorPromptSheet(req, onClearPrompt)
        is WebPromptRequest.Alert -> WebAlertPromptSheet(req, onClearPrompt)
        is WebPromptRequest.Confirm -> WebConfirmPromptSheet(req, onClearPrompt)
        is WebPromptRequest.TextInput -> WebTextPromptSheet(req, onClearPrompt)
        is WebPromptRequest.Auth -> WebAuthPromptSheet(req, onClearPrompt)
        is WebPromptRequest.AllowOrDenyPrompt -> WebAllowDenyPromptSheet(req, onClearPrompt)
    }
}

@Composable
private fun WebChoicePromptSheet(
    request: WebPromptRequest.Choice,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val isMultiple = request.type == WebChoiceType.MULTIPLE
    var query by remember(request.id) { mutableStateOf("") }
    val showSearch = remember(request.choices) { countSelectableWebChoices(request.choices) >= 10 }
    val rows = remember(request.choices, query) { filterWebChoices(request.choices, query) }
    val selectedIds = remember(request.id) {
        mutableStateListOf<String>().apply {
            addAll(collectInitiallySelectedChoiceIds(request.choices))
        }
    }
    val listState = rememberLazyListState()

    LaunchedEffect(request.id) {
        val firstSelectedIndex = rows.indexOfFirst {
            it is FlatWebChoiceRow.Option && it.selected
        }
        if (firstSelectedIndex > 0) {
            listState.scrollToItem(firstSelectedIndex)
        }
    }

    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        scrollableBody = false,
        footer = if (isMultiple) {
            {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MBrowserSecondaryButton(
                        label = "Сбросить",
                        enabled = selectedIds.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        onClick = { selectedIds.clear() },
                    )
                    val doneLabel = if (selectedIds.isNotEmpty()) {
                        "Готово (${selectedIds.size})"
                    } else {
                        "Готово"
                    }
                    MBrowserPrimaryButton(
                        label = doneLabel,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onClearPrompt(request.id)
                            request.onConfirmMultiple(selectedIds.toList())
                        },
                    )
                }
            }
        } else null,
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
        if (showSearch) {
            MBrowserTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Поиск по списку",
                leading = {
                    Icon(
                        imageVector = MBrowserIcons.Search,
                        contentDescription = null,
                        tint = c.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailing = if (query.isNotEmpty()) {
                    {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Close,
                            contentDescription = "Очистить поиск",
                            onClick = { query = "" },
                            iconSize = 18.dp,
                        )
                    }
                } else null,
            )
        }
        if (rows.isEmpty()) {
            EmptyStateView(
                icon = MBrowserIcons.Search,
                title = "Ничего не найдено",
                detail = if (query.isNotBlank()) "Попробуйте изменить запрос" else "Список вариантов пуст",
                actionLabel = if (query.isNotBlank()) "Сбросить поиск" else null,
                onAction = if (query.isNotBlank()) { { query = "" } } else null,
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = rows,
                    key = { idx, row ->
                        when (row) {
                            is FlatWebChoiceRow.GroupHeader -> "grp-$idx-${row.label}"
                            is FlatWebChoiceRow.Separator -> "sep-$idx"
                            is FlatWebChoiceRow.Option -> "opt-$idx-${row.id}"
                        }
                    },
                ) { _, row ->
                    when (row) {
                        is FlatWebChoiceRow.GroupHeader -> {
                            Text(
                                text = row.label,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = if (row.disabled) c.inkSecondary.copy(alpha = 0.55f) else c.inkSecondary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 4.dp),
                            )
                        }
                        FlatWebChoiceRow.Separator -> {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 4.dp),
                                thickness = 1.dp,
                                color = c.divider,
                            )
                        }
                        is FlatWebChoiceRow.Option -> {
                            val isSelected = if (isMultiple) row.id in selectedIds else row.selected
                            val textAlpha = if (row.disabled) 0.45f else 1f
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MBrowserTokens.TouchTarget)
                                    .clip(MBrowserTokens.ControlShape)
                                    .background(if (isSelected) c.accentQuiet else Color.Transparent)
                                    .clickable(
                                        enabled = !row.disabled,
                                        role = if (isMultiple) Role.Checkbox else Role.RadioButton,
                                    ) {
                                        if (isMultiple) {
                                            if (row.id in selectedIds) selectedIds.remove(row.id)
                                            else selectedIds.add(row.id)
                                        } else {
                                            onClearPrompt(request.id)
                                            request.onConfirmSingle(row.id)
                                        }
                                    }
                                    .semantics {
                                        stateDescription = if (isSelected) "Выбрано" else "Не выбрано"
                                    }
                                    .padding(
                                        start = if (row.indented) 22.dp else 12.dp,
                                        end = 12.dp,
                                        top = 8.dp,
                                        bottom = 8.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = row.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = (if (isSelected) c.accent else c.ink).copy(alpha = textAlpha),
                                    modifier = Modifier.weight(1f),
                                )
                                if (isMultiple) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (isSelected) c.accent.copy(alpha = textAlpha) else Color.Transparent)
                                            .border(
                                                width = 1.5.dp,
                                                color = (if (isSelected) c.accent else c.controlOutline).copy(alpha = textAlpha),
                                                shape = RoundedCornerShape(6.dp),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = MBrowserIcons.Check,
                                                contentDescription = null,
                                                tint = c.onAccent,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                } else if (isSelected) {
                                    Icon(
                                        imageVector = MBrowserIcons.Check,
                                        contentDescription = "Выбрано",
                                        tint = c.accent.copy(alpha = textAlpha),
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WebDateTimePromptSheet(
    request: WebPromptRequest.DateTime,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val todayUtcMillis = remember(request.id) {
        LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }
    val initialDateMillis = remember(request.id) {
        when (request.type) {
            WebDateTimeType.DATETIME_LOCAL -> parseIsoDateTimeLocal(request.defaultValue)?.first
            else -> parseIsoDateToUtcMillis(request.defaultValue)
        } ?: todayUtcMillis
    }
    val initialTime = remember(request.id) {
        when (request.type) {
            WebDateTimeType.DATETIME_LOCAL ->
                parseIsoDateTimeLocal(request.defaultValue)?.let { it.second to it.third }
            else -> parseIsoTime(request.defaultValue)
        } ?: LocalTime.now().let { it.hour to it.minute }
    }
    val initialMonth = remember(request.id) {
        parseIsoMonth(request.defaultValue) ?: LocalDate.now().let { it.year to it.monthValue }
    }
    val initialWeek = remember(request.id) {
        parseIsoWeek(request.defaultValue) ?: LocalDate.now().let {
            it.get(IsoFields.WEEK_BASED_YEAR) to it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
        }
    }

    val selectableDates = remember(request.id, request.minValue, request.maxValue) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                isUtcDateWithinBounds(utcTimeMillis, request.minValue, request.maxValue)

            override fun isSelectableYear(year: Int): Boolean {
                val minYear = parseIsoDateToUtcMillis(request.minValue)?.let {
                    Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).year
                }
                val maxYear = parseIsoDateToUtcMillis(request.maxValue)?.let {
                    Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).year
                }
                if (minYear != null && year < minYear) return false
                if (maxYear != null && year > maxYear) return false
                return true
            }
        }
    }

    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = initialDateMillis,
        selectableDates = selectableDates,
    )
    val timeState = rememberTimePickerState(
        initialHour = initialTime.first,
        initialMinute = initialTime.second,
        is24Hour = DateFormat.is24HourFormat(context),
    )

    var selectedMonthYear by remember(request.id) { mutableIntStateOf(initialMonth.first) }
    var selectedMonth by remember(request.id) { mutableIntStateOf(initialMonth.second) }
    var browsingMonthYear by remember(request.id) { mutableIntStateOf(initialMonth.first) }

    var selectedWeekYear by remember(request.id) { mutableIntStateOf(initialWeek.first) }
    var selectedWeek by remember(request.id) { mutableIntStateOf(initialWeek.second) }
    var browsingWeekYear by remember(request.id) { mutableIntStateOf(initialWeek.first) }

    var dateTimeTab by remember(request.id) { mutableIntStateOf(0) }

    val datePickerColors = DatePickerDefaults.colors(
        containerColor = c.surface,
        titleContentColor = c.ink,
        headlineContentColor = c.ink,
        weekdayContentColor = c.inkSecondary,
        subheadContentColor = c.inkSecondary,
        navigationContentColor = c.ink,
        yearContentColor = c.ink,
        disabledYearContentColor = c.inkSecondary.copy(alpha = 0.45f),
        currentYearContentColor = c.accent,
        selectedYearContentColor = c.onAccent,
        selectedYearContainerColor = c.accent,
        dayContentColor = c.ink,
        disabledDayContentColor = c.inkSecondary.copy(alpha = 0.4f),
        selectedDayContentColor = c.onAccent,
        selectedDayContainerColor = c.accent,
        todayContentColor = c.accent,
        todayDateBorderColor = c.accent,
        dividerColor = c.divider,
    )

    val timePickerColors = TimePickerDefaults.colors(
        clockDialColor = c.surfaceQuiet,
        clockDialSelectedContentColor = c.onAccent,
        clockDialUnselectedContentColor = c.ink,
        selectorColor = c.accent,
        containerColor = c.surface,
        periodSelectorBorderColor = c.controlOutline,
        periodSelectorSelectedContainerColor = c.accentQuiet,
        periodSelectorUnselectedContainerColor = c.surface,
        periodSelectorSelectedContentColor = c.accent,
        periodSelectorUnselectedContentColor = c.inkSecondary,
        timeSelectorSelectedContainerColor = c.accentQuiet,
        timeSelectorUnselectedContainerColor = c.surfaceQuiet,
        timeSelectorSelectedContentColor = c.accent,
        timeSelectorUnselectedContentColor = c.ink,
    )

    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }

    val confirmValue: () -> String = {
        when (request.type) {
            WebDateTimeType.DATE -> formatUtcMillisToIsoDate(dateState.selectedDateMillis ?: todayUtcMillis)
            WebDateTimeType.TIME -> formatIsoTime(timeState.hour, timeState.minute)
            WebDateTimeType.DATETIME_LOCAL -> formatIsoDateTimeLocal(
                dateState.selectedDateMillis ?: todayUtcMillis,
                timeState.hour,
                timeState.minute,
            )
            WebDateTimeType.MONTH -> formatIsoMonth(selectedMonthYear, selectedMonth)
            WebDateTimeType.WEEK -> formatIsoWeek(selectedWeekYear, selectedWeek)
        }
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        scrollableBody = false,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MBrowserTextButton(
                    label = "Очистить",
                    onClick = {
                        onClearPrompt(request.id)
                        request.onConfirm("")
                    },
                )
                Spacer(Modifier.weight(1f))
                MBrowserSecondaryButton(
                    label = "Отмена",
                    onClick = dismiss,
                )
                MBrowserPrimaryButton(
                    label = "Готово",
                    onClick = {
                        onClearPrompt(request.id)
                        request.onConfirm(confirmValue())
                    },
                )
            }
        },
    ) {
        when (request.type) {
            WebDateTimeType.DATE -> {
                DatePicker(
                    state = dateState,
                    colors = datePickerColors,
                    showModeToggle = true,
                    title = null,
                    headline = null,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            WebDateTimeType.TIME -> {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    TimePicker(
                        state = timeState,
                        colors = timePickerColors,
                    )
                }
            }
            WebDateTimeType.DATETIME_LOCAL -> {
                MinimalSegmentedTabs(
                    options = listOf("Дата", "Время"),
                    selectedIndex = dateTimeTab,
                    onSelect = { dateTimeTab = it },
                )
                if (dateTimeTab == 0) {
                    DatePicker(
                        state = dateState,
                        colors = datePickerColors,
                        showModeToggle = true,
                        title = null,
                        headline = null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        TimePicker(
                            state = timeState,
                            colors = timePickerColors,
                        )
                    }
                }
            }
            WebDateTimeType.MONTH -> {
                YearStepperRow(
                    year = browsingMonthYear,
                    onPrev = { if (browsingMonthYear > 1) browsingMonthYear -= 1 },
                    onNext = { if (browsingMonthYear < 9999) browsingMonthYear += 1 },
                )
                val months = remember {
                    listOf("Янв", "Фев", "Мар", "Апр", "Май", "Июн", "Июл", "Авг", "Сен", "Окт", "Ноя", "Дек")
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (rowIdx in 0 until 4) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (colIdx in 0 until 3) {
                                val m = rowIdx * 3 + colIdx + 1
                                val enabled = isYearMonthWithinBounds(browsingMonthYear, m, request.minValue, request.maxValue)
                                val isSelected = browsingMonthYear == selectedMonthYear && m == selectedMonth
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = MBrowserTokens.TouchTarget)
                                        .clip(MBrowserTokens.ControlShape)
                                        .clickable(enabled = enabled) {
                                            selectedMonthYear = browsingMonthYear
                                            selectedMonth = m
                                        },
                                    shape = MBrowserTokens.ControlShape,
                                    color = when {
                                        isSelected -> c.accent
                                        else -> c.surfaceQuiet
                                    },
                                    border = if (isSelected) null else BorderStroke(c.controlBorderWidth, c.divider),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = months[m - 1],
                                            style = MaterialTheme.typography.labelLarge,
                                            color = when {
                                                isSelected -> c.onAccent
                                                !enabled -> c.inkSecondary.copy(alpha = 0.45f)
                                                else -> c.ink
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            WebDateTimeType.WEEK -> {
                YearStepperRow(
                    year = browsingWeekYear,
                    onPrev = { if (browsingWeekYear > 1) browsingWeekYear -= 1 },
                    onNext = { if (browsingWeekYear < 9999) browsingWeekYear += 1 },
                )
                val weekCount = remember(browsingWeekYear) { isoWeekCountInYear(browsingWeekYear) }
                val formatter = remember { DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("ru")) }
                val weekListState = rememberLazyListState()
                LaunchedEffect(request.id, browsingWeekYear) {
                    if (browsingWeekYear == selectedWeekYear && selectedWeek in 1..weekCount) {
                        weekListState.scrollToItem((selectedWeek - 1).coerceAtLeast(0))
                    }
                }
                LazyColumn(
                    state = weekListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(weekCount) { idx ->
                        val weekNum = idx + 1
                        val enabled = isIsoWeekWithinBounds(browsingWeekYear, weekNum, request.minValue, request.maxValue)
                        val isSelected = browsingWeekYear == selectedWeekYear && weekNum == selectedWeek
                        val (startDate, endDate) = remember(browsingWeekYear, weekNum) {
                            isoWeekDateRange(browsingWeekYear, weekNum)
                        }
                        val spanLabel = "${startDate.format(formatter)} – ${endDate.format(formatter)}"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = MBrowserTokens.TouchTarget)
                                .clip(MBrowserTokens.ControlShape)
                                .background(if (isSelected) c.accentQuiet else Color.Transparent)
                                .clickable(enabled = enabled, role = Role.RadioButton) {
                                    selectedWeekYear = browsingWeekYear
                                    selectedWeek = weekNum
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Неделя $weekNum",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = when {
                                        isSelected -> c.accent
                                        !enabled -> c.inkSecondary.copy(alpha = 0.45f)
                                        else -> c.ink
                                    },
                                )
                                Text(
                                    text = spanLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary.copy(alpha = if (enabled) 1f else 0.45f),
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = MBrowserIcons.Check,
                                    contentDescription = "Выбрано",
                                    tint = c.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun YearStepperRow(
    year: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        MBrowserIconButton(
            icon = MBrowserIcons.ChevronLeft,
            contentDescription = "Предыдущий год",
            onClick = onPrev,
        )
        Text(
            text = year.toString(),
            style = MaterialTheme.typography.titleLarge,
            color = c.ink,
            textAlign = TextAlign.Center,
        )
        MBrowserIconButton(
            icon = MBrowserIcons.Next,
            contentDescription = "Следующий год",
            onClick = onNext,
        )
    }
}

@Composable
private fun WebColorPromptSheet(
    request: WebPromptRequest.Color,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val initialHex = remember(request.id) {
        normalizeHexColor(request.defaultValue) ?: "#155b5d"
    }
    var hexInput by remember(request.id) { mutableStateOf(initialHex) }
    val normalizedHex = normalizeHexColor(hexInput)
    val previewColor = normalizedHex?.let { AccentContrastValidator.parseStrictHex(it) }
    val palette = remember(request.predefinedValues) {
        val defaults = listOf(
            "#000000", "#4b5563", "#9ca3af", "#ffffff",
            "#922e2c", "#dc2626", "#ea580c", "#d97706",
            "#365f3d", "#16a34a", "#155b5d", "#0d9488",
            "#2563eb", "#4f46e5", "#54436e", "#9333ea",
            "#db2777", "#e11d48",
        )
        (request.predefinedValues + defaults).distinct()
    }

    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = "Отмена",
                    modifier = Modifier.weight(1f),
                    onClick = dismiss,
                )
                MBrowserPrimaryButton(
                    label = "Применить",
                    enabled = normalizedHex != null,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        normalizedHex?.let { hex ->
                            onClearPrompt(request.id)
                            request.onConfirm(hex)
                        }
                    },
                )
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(MBrowserTokens.ControlShape)
                    .background(previewColor ?: c.surfaceQuiet)
                    .border(c.controlBorderWidth, c.controlOutline, MBrowserTokens.ControlShape),
            )
            MBrowserTextField(
                value = hexInput,
                onValueChange = { hexInput = it },
                label = "Код цвета",
                placeholder = "#RRGGBB",
                errorText = if (hexInput.isNotBlank() && normalizedHex == null) "Укажите цвет в формате #RRGGBB" else null,
                modifier = Modifier.weight(1f),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            palette.forEach { swatchHex ->
                val swatchColor = AccentContrastValidator.parseStrictHex(swatchHex) ?: return@forEach
                val isSelected = normalizedHex == swatchHex
                Box(
                    modifier = Modifier
                        .size(MBrowserTokens.TouchTarget)
                        .clip(CircleShape)
                        .background(swatchColor)
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) c.accent else c.controlOutline,
                            shape = CircleShape,
                        )
                        .clickable { hexInput = swatchHex },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        val onSwatch = if (AccentContrastValidator.contrastRatio(swatchColor, Color.White) >= 3.0) {
                            Color.White
                        } else {
                            Color.Black
                        }
                        Icon(
                            imageVector = MBrowserIcons.Check,
                            contentDescription = "Выбрано",
                            tint = onSwatch,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WebAlertPromptSheet(
    request: WebPromptRequest.Alert,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }
    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                MBrowserPrimaryButton(
                    label = "Понятно",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = dismiss,
                )
            }
        },
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyLarge,
                color = c.ink,
            )
        }
    }
}

@Composable
private fun WebConfirmPromptSheet(
    request: WebPromptRequest.Confirm,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }
    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = "Отмена",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onConfirm(false)
                    },
                )
                MBrowserPrimaryButton(
                    label = "Подтвердить",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onConfirm(true)
                    },
                )
            }
        },
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyLarge,
                color = c.ink,
            )
        }
    }
}

@Composable
private fun WebTextPromptSheet(
    request: WebPromptRequest.TextInput,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    var value by remember(request.id) { mutableStateOf(request.defaultValue) }
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }
    val submit: () -> Unit = {
        onClearPrompt(request.id)
        request.onConfirm(value)
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = "Отмена",
                    modifier = Modifier.weight(1f),
                    onClick = dismiss,
                )
                MBrowserPrimaryButton(
                    label = "Готово",
                    modifier = Modifier.weight(1f),
                    onClick = submit,
                )
            }
        },
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
        }
        MBrowserTextField(
            value = value,
            onValueChange = { value = it },
            placeholder = "Введите текст",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
    }
}

@Composable
private fun WebAuthPromptSheet(
    request: WebPromptRequest.Auth,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    var username by remember(request.id) { mutableStateOf(request.initialUsername) }
    var password by remember(request.id) { mutableStateOf(request.initialPassword) }
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }
    val submit: () -> Unit = {
        onClearPrompt(request.id)
        if (request.onlyPassword) {
            request.onConfirmPasswordOnly(password)
        } else {
            request.onConfirmCredentials(username, password)
        }
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = "Отмена",
                    modifier = Modifier.weight(1f),
                    onClick = dismiss,
                )
                MBrowserPrimaryButton(
                    label = "Войти",
                    modifier = Modifier.weight(1f),
                    onClick = submit,
                )
            }
        },
    ) {
        if (request.previousFailed) {
            StatusBox(
                title = "Предыдущая попытка отклонена",
                detail = "Проверьте логин или пароль и повторите вход.",
                tone = SemanticTone.ERROR,
            )
        }
        if (request.hostUri.isNotBlank()) {
            Text(
                text = request.hostUri,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
        }
        if (!request.onlyPassword) {
            MBrowserTextField(
                value = username,
                onValueChange = { username = it },
                label = "Имя пользователя",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
        }
        MBrowserTextField(
            value = password,
            onValueChange = { password = it },
            label = "Пароль",
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
    }
}

@Composable
private fun WebAllowDenyPromptSheet(
    request: WebPromptRequest.AllowOrDenyPrompt,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val (denyLabel, allowLabel) = when (request.kind) {
        WebAllowPromptKind.BEFORE_UNLOAD -> "Остаться" to "Покинуть"
        WebAllowPromptKind.REPOST_CONFIRM -> "Отмена" to "Повторить"
        WebAllowPromptKind.POPUP -> "Заблокировать" to "Разрешить"
    }
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = denyLabel,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onDecision(false)
                    },
                )
                MBrowserPrimaryButton(
                    label = allowLabel,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onDecision(true)
                    },
                )
            }
        },
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyLarge,
                color = c.ink,
            )
        }
    }
}
