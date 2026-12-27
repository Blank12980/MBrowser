@file:OptIn(ExperimentalMaterial3Api::class)

package app.mbrowser.ui.screens

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.WebDateTimeType
import app.mbrowser.engine.WebPromptRequest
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
import app.mbrowser.engine.parseIsoDateTimeLocal
import app.mbrowser.engine.parseIsoDateToUtcMillis
import app.mbrowser.engine.parseIsoMonth
import app.mbrowser.engine.parseIsoTime
import app.mbrowser.engine.parseIsoWeek
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.MinimalSegmentedTabs
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.IsoFields
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

@Composable
internal fun WebDateTimePromptSheet(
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
                return (minYear == null || year >= minYear) && (maxYear == null || year <= maxYear)
            }
        }
    }

    val yearRange = remember(request.id, initialDateMillis, request.minValue, request.maxValue) {
        val initYear = Instant.ofEpochMilli(initialDateMillis).atZone(ZoneOffset.UTC).year
        val minYear = parseIsoDateToUtcMillis(request.minValue)?.let {
            Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).year
        }
        val maxYear = parseIsoDateToUtcMillis(request.maxValue)?.let {
            Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).year
        }
        val defaultRange = androidx.compose.material3.DatePickerDefaults.YearRange
        val lo = listOfNotNull(defaultRange.first, initYear, minYear).min().coerceIn(1, 9999)
        val hi = listOfNotNull(defaultRange.last, initYear, maxYear).max().coerceIn(lo, 9999)
        lo..hi
    }
    val safeInitialDateMillis = remember(initialDateMillis, yearRange) {
        val zdt = Instant.ofEpochMilli(initialDateMillis).atZone(ZoneOffset.UTC).toLocalDate()
        val clampedYear = zdt.year.coerceIn(yearRange.first, yearRange.last)
        if (clampedYear == zdt.year) initialDateMillis
        else zdt.withYear(clampedYear).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }

    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = safeInitialDateMillis,
        yearRange = yearRange,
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
        clockDialContentColor = c.ink,
        selectorColor = c.accent,
        containerColor = c.surface,
        periodSelectorBorderColor = c.controlOutline,
        periodSelectorSelectedContainerColor = c.accentQuiet,
        periodSelectorContainerColor = c.surface,
        periodSelectorSelectedContentColor = c.accent,
        periodSelectorContentColor = c.inkSecondary,
        timeSelectorSelectedContainerColor = c.accentQuiet,
        timeSelectorContainerColor = c.surfaceQuiet,
        timeSelectorSelectedContentColor = c.accent,
        timeSelectorContentColor = c.ink,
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
        scrollableBody = true,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MBrowserTextButton(
                    label = stringResource(R.string.common_clear),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onConfirm("")
                    },
                )
                Spacer(Modifier.weight(1f))
                MBrowserSecondaryButton(label = stringResource(R.string.common_cancel), onClick = dismiss)
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_done),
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
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TimePicker(state = timeState, colors = timePickerColors)
                }
            }
            WebDateTimeType.DATETIME_LOCAL -> {
                MinimalSegmentedTabs(
                    options = listOf(
                        stringResource(R.string.dt_date_label),
                        stringResource(R.string.dt_time_label),
                    ),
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
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TimePicker(state = timeState, colors = timePickerColors)
                    }
                }
            }
            WebDateTimeType.MONTH -> {
                MonthPickerBody(
                    browsingYear = browsingMonthYear,
                    selectedYear = selectedMonthYear,
                    selectedMonth = selectedMonth,
                    minValue = request.minValue,
                    maxValue = request.maxValue,
                    onPrevYear = { if (browsingMonthYear > 1) browsingMonthYear -= 1 },
                    onNextYear = { if (browsingMonthYear < 9999) browsingMonthYear += 1 },
                    onSelect = { month ->
                        selectedMonthYear = browsingMonthYear
                        selectedMonth = month
                    },
                )
            }
            WebDateTimeType.WEEK -> {
                WeekPickerBody(
                    requestId = request.id,
                    browsingYear = browsingWeekYear,
                    selectedYear = selectedWeekYear,
                    selectedWeek = selectedWeek,
                    minValue = request.minValue,
                    maxValue = request.maxValue,
                    onPrevYear = { if (browsingWeekYear > 1) browsingWeekYear -= 1 },
                    onNextYear = { if (browsingWeekYear < 9999) browsingWeekYear += 1 },
                    onSelect = { weekNum ->
                        selectedWeekYear = browsingWeekYear
                        selectedWeek = weekNum
                    },
                )
            }
        }
    }
}

@Composable
private fun MonthPickerBody(
    browsingYear: Int,
    selectedYear: Int,
    selectedMonth: Int,
    minValue: String,
    maxValue: String,
    onPrevYear: () -> Unit,
    onNextYear: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val c = MBrowserColors
    YearStepperRow(year = browsingYear, onPrev = onPrevYear, onNext = onNextYear)
    val months = listOf(
        stringResource(R.string.month_short_jan),
        stringResource(R.string.month_short_feb),
        stringResource(R.string.month_short_mar),
        stringResource(R.string.month_short_apr),
        stringResource(R.string.month_short_may),
        stringResource(R.string.month_short_jun),
        stringResource(R.string.month_short_jul),
        stringResource(R.string.month_short_aug),
        stringResource(R.string.month_short_sep),
        stringResource(R.string.month_short_oct),
        stringResource(R.string.month_short_nov),
        stringResource(R.string.month_short_dec),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (rowIdx in 0 until 4) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (colIdx in 0 until 3) {
                    val m = rowIdx * 3 + colIdx + 1
                    val enabled = isYearMonthWithinBounds(browsingYear, m, minValue, maxValue)
                    val isSelected = browsingYear == selectedYear && m == selectedMonth
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = MBrowserTokens.TouchTarget)
                            .clip(MBrowserTokens.ControlShape)
                            .clickable(enabled = enabled, role = Role.RadioButton) { onSelect(m) },
                        shape = MBrowserTokens.ControlShape,
                        color = if (isSelected) c.accent else c.surfaceQuiet,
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

@Composable
private fun WeekPickerBody(
    requestId: String,
    browsingYear: Int,
    selectedYear: Int,
    selectedWeek: Int,
    minValue: String,
    maxValue: String,
    onPrevYear: () -> Unit,
    onNextYear: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val c = MBrowserColors
    YearStepperRow(year = browsingYear, onPrev = onPrevYear, onNext = onNextYear)
    val weekCount = remember(browsingYear) { isoWeekCountInYear(browsingYear) }
    val locale = LocalLocale.current.platformLocale
    val formatter = remember(locale) { DateTimeFormatter.ofPattern("d MMM", locale) }
    val weekListState = rememberLazyListState()
    LaunchedEffect(requestId, browsingYear) {
        if (browsingYear == selectedYear && selectedWeek in 1..weekCount) {
            weekListState.scrollToItem((selectedWeek - 1).coerceAtLeast(0))
        }
    }
    LazyColumn(
        state = weekListState,
        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(weekCount) { idx ->
            val weekNum = idx + 1
            val enabled = isIsoWeekWithinBounds(browsingYear, weekNum, minValue, maxValue)
            val isSelected = browsingYear == selectedYear && weekNum == selectedWeek
            val (startDate, endDate) = remember(browsingYear, weekNum) {
                isoWeekDateRange(browsingYear, weekNum)
            }
            val spanLabel = "${startDate.format(formatter)} – ${endDate.format(formatter)}"
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MBrowserTokens.TouchTarget)
                    .clip(MBrowserTokens.ControlShape)
                    .background(if (isSelected) c.accentQuiet else Color.Transparent)
                    .clickable(enabled = enabled, role = Role.RadioButton) { onSelect(weekNum) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dt_week_num, weekNum),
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
                        MBrowserIcons.Check,
                        contentDescription = stringResource(R.string.prompt_selected),
                        tint = c.accent,
                        modifier = Modifier.size(20.dp),
                    )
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
            contentDescription = stringResource(R.string.dt_prev_year),
            onClick = onPrev,
        )
        Text(text = year.toString(), style = MaterialTheme.typography.titleLarge, color = c.ink, textAlign = TextAlign.Center)
        MBrowserIconButton(
            icon = MBrowserIcons.Next,
            contentDescription = stringResource(R.string.dt_next_year),
            onClick = onNext,
        )
    }
}
