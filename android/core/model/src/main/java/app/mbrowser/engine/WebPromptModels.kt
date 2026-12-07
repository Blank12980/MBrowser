package app.mbrowser.engine

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import java.util.Locale

enum class WebChoiceType { MENU, SINGLE, MULTIPLE }

enum class WebDateTimeType { DATE, TIME, DATETIME_LOCAL, MONTH, WEEK }

enum class WebAllowPromptKind { BEFORE_UNLOAD, REPOST_CONFIRM, POPUP }

data class WebChoiceOption(
    val id: String,
    val label: String,
    val disabled: Boolean = false,
    val selected: Boolean = false,
    val separator: Boolean = false,
    val children: List<WebChoiceOption> = emptyList(),
    val isGroup: Boolean = false,
)

sealed interface FlatWebChoiceRow {
    data class GroupHeader(val label: String, val disabled: Boolean) : FlatWebChoiceRow
    data object Separator : FlatWebChoiceRow
    data class Option(
        val id: String,
        val label: String,
        val disabled: Boolean,
        val selected: Boolean,
        val indented: Boolean,
    ) : FlatWebChoiceRow
}

sealed interface WebPromptRequest {
    val id: String
    val tabId: String
    val onDismiss: () -> Unit

    data class Choice(
        override val id: String,
        override val tabId: String,
        val title: String,
        val message: String,
        val type: WebChoiceType,
        val choices: List<WebChoiceOption>,
        val onConfirmSingle: (String) -> Unit,
        val onConfirmMultiple: (List<String>) -> Unit,
        override val onDismiss: () -> Unit,
    ) : WebPromptRequest

    data class DateTime(
        override val id: String,
        override val tabId: String,
        val title: String,
        val type: WebDateTimeType,
        val defaultValue: String,
        val minValue: String,
        val maxValue: String,
        val stepValue: String,
        val onConfirm: (String) -> Unit,
        override val onDismiss: () -> Unit,
    ) : WebPromptRequest

    data class Color(
        override val id: String,
        override val tabId: String,
        val title: String,
        val defaultValue: String,
        val predefinedValues: List<String>,
        val onConfirm: (String) -> Unit,
        override val onDismiss: () -> Unit,
    ) : WebPromptRequest

    data class Alert(
        override val id: String,
        override val tabId: String,
        val title: String,
        val message: String,
        override val onDismiss: () -> Unit,
    ) : WebPromptRequest

    data class Confirm(
        override val id: String,
        override val tabId: String,
        val title: String,
        val message: String,
        val onConfirm: (Boolean) -> Unit,
        override val onDismiss: () -> Unit,
    ) : WebPromptRequest

    data class TextInput(
        override val id: String,
        override val tabId: String,
        val title: String,
        val message: String,
        val defaultValue: String,
        val onConfirm: (String) -> Unit,
        override val onDismiss: () -> Unit,
    ) : WebPromptRequest

    data class Auth(
        override val id: String,
        override val tabId: String,
        val title: String,
        val message: String,
        val hostUri: String,
        val isProxy: Boolean,
        val onlyPassword: Boolean,
        val previousFailed: Boolean,
        val initialUsername: String,
        val initialPassword: String,
        val onConfirmPasswordOnly: (String) -> Unit,
        val onConfirmCredentials: (String, String) -> Unit,
        override val onDismiss: () -> Unit,
    ) : WebPromptRequest

    data class AllowOrDenyPrompt(
        override val id: String,
        override val tabId: String,
        val kind: WebAllowPromptKind,
        val title: String,
        val message: String,
        val targetUri: String,
        val onDecision: (Boolean) -> Unit,
        override val onDismiss: () -> Unit,
    ) : WebPromptRequest
}

fun flattenWebChoices(
    choices: List<WebChoiceOption>,
    parentDisabled: Boolean = false,
    depth: Int = 0,
): List<FlatWebChoiceRow> {
    val raw = mutableListOf<FlatWebChoiceRow>()
    fun walk(items: List<WebChoiceOption>, disabledParent: Boolean, curDepth: Int) {
        for (choice in items) {
            if (choice.separator) {
                raw += FlatWebChoiceRow.Separator
                continue
            }
            val effectiveDisabled = disabledParent || choice.disabled
            if (choice.isGroup || choice.children.isNotEmpty()) {
                if (choice.label.isNotBlank()) {
                    raw += FlatWebChoiceRow.GroupHeader(
                        label = choice.label,
                        disabled = effectiveDisabled,
                    )
                }
                walk(choice.children, effectiveDisabled, curDepth + 1)
            } else {
                raw += FlatWebChoiceRow.Option(
                    id = choice.id,
                    label = choice.label,
                    disabled = effectiveDisabled,
                    selected = choice.selected,
                    indented = curDepth > 0,
                )
            }
        }
    }
    walk(choices, parentDisabled, depth)
    return normalizeSeparators(raw)
}

private fun normalizeSeparators(rows: List<FlatWebChoiceRow>): List<FlatWebChoiceRow> {
    val cleaned = ArrayList<FlatWebChoiceRow>(rows.size)
    for (row in rows) {
        if (row is FlatWebChoiceRow.Separator) {
            if (cleaned.isEmpty() || cleaned.last() is FlatWebChoiceRow.Separator) continue
        }
        cleaned += row
    }
    while (cleaned.lastOrNull() is FlatWebChoiceRow.Separator) {
        cleaned.removeAt(cleaned.lastIndex)
    }
    return cleaned
}

fun filterWebChoices(
    choices: List<WebChoiceOption>,
    query: String,
): List<FlatWebChoiceRow> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return flattenWebChoices(choices)

    val out = mutableListOf<FlatWebChoiceRow>()
    fun appendGroupMatch(choice: WebChoiceOption, effectiveDisabled: Boolean, curDepth: Int) {
        if (choice.label.contains(trimmed, ignoreCase = true)) {
            if (choice.label.isNotBlank()) out += FlatWebChoiceRow.GroupHeader(choice.label, effectiveDisabled)
            // Group title itself matched: include all non-separator items inside it.
            out += flattenWebChoices(choice.children, effectiveDisabled, curDepth + 1)
                .filterNot { it is FlatWebChoiceRow.Separator }
        } else {
            val childRows = mutableListOf<FlatWebChoiceRow>()
            collectMatchingChildren(choice.children, trimmed, effectiveDisabled, curDepth + 1, childRows)
            if (childRows.isNotEmpty()) {
                if (choice.label.isNotBlank()) out += FlatWebChoiceRow.GroupHeader(choice.label, effectiveDisabled)
                out.addAll(childRows)
            }
        }
    }

    for (choice in choices) {
        if (choice.separator) continue
        val effectiveDisabled = choice.disabled
        when {
            choice.isGroup || choice.children.isNotEmpty() -> appendGroupMatch(choice, effectiveDisabled, 0)
            choice.label.contains(trimmed, ignoreCase = true) -> out += FlatWebChoiceRow.Option(
                id = choice.id,
                label = choice.label,
                disabled = effectiveDisabled,
                selected = choice.selected,
                indented = false,
            )
        }
    }
    return out
}

private fun collectMatchingChildren(
    items: List<WebChoiceOption>,
    query: String,
    disabledParent: Boolean,
    depth: Int,
    out: MutableList<FlatWebChoiceRow>,
) {
    for (child in items) {
        if (child.separator) continue
        val effectiveDisabled = disabledParent || child.disabled
        if (child.isGroup || child.children.isNotEmpty()) {
            val nested = mutableListOf<FlatWebChoiceRow>()
            if (child.label.contains(query, ignoreCase = true)) {
                nested += flattenWebChoices(child.children, effectiveDisabled, depth + 1)
                    .filterNot { it is FlatWebChoiceRow.Separator }
            } else {
                collectMatchingChildren(child.children, query, effectiveDisabled, depth + 1, nested)
            }
            if (nested.isNotEmpty()) {
                if (child.label.isNotBlank()) {
                    out += FlatWebChoiceRow.GroupHeader(child.label, effectiveDisabled)
                }
                out.addAll(nested)
            }
        } else if (child.label.contains(query, ignoreCase = true)) {
            out += FlatWebChoiceRow.Option(
                id = child.id,
                label = child.label,
                disabled = effectiveDisabled,
                selected = child.selected,
                indented = depth > 0,
            )
        }
    }
}

fun countSelectableWebChoices(choices: List<WebChoiceOption>): Int {
    var count = 0
    for (choice in choices) {
        if (choice.separator) continue
        if (choice.isGroup || choice.children.isNotEmpty()) {
            count += countSelectableWebChoices(choice.children)
        } else {
            count += 1
        }
    }
    return count
}

fun collectInitiallySelectedChoiceIds(choices: List<WebChoiceOption>): Set<String> {
    val selected = linkedSetOf<String>()
    fun walk(items: List<WebChoiceOption>) {
        for (choice in items) {
            if (choice.separator) continue
            if (choice.isGroup || choice.children.isNotEmpty()) {
                walk(choice.children)
            } else if (choice.selected) {
                selected += choice.id
            }
        }
    }
    walk(choices)
    return selected
}

fun parseIsoDateToUtcMillis(raw: String): Long? {
    val datePart = raw.trim().substringBefore('T').substringBefore(' ')
    if (datePart.isEmpty()) return null
    val date = runCatching { LocalDate.parse(datePart) }.getOrNull() ?: return null
    return date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
}

fun formatUtcMillisToIsoDate(utcMillis: Long): String =
    Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate().toString()

fun parseIsoTime(raw: String): Pair<Int, Int>? {
    val cleaned = raw.trim().substringAfter('T', raw.trim()).substringAfter(' ')
    if (cleaned.isEmpty()) return null
    val parts = cleaned.split(':')
    if (parts.size < 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].take(2).toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour to minute
}

private const val MAX_HOUR = 23
private const val MAX_MINUTE = 59
private const val MAX_MONTH = 12
private const val MIN_YEAR = 1
private const val MAX_YEAR = 9999
private const val ISO_YEAR_WEEK_ANCHOR_MONTH = 12
private const val ISO_YEAR_WEEK_ANCHOR_DAY = 28
private const val JAN_ANCHOR_DAY = 4
private const val DAYS_TO_SUNDAY = 6L
private const val SHORT_HEX_LENGTH = 3
private const val LONG_HEX_LENGTH = 6
private const val WEEK_KEY_MULTIPLIER = 100

fun formatIsoTime(hour: Int, minute: Int): String =
    String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, MAX_HOUR), minute.coerceIn(0, MAX_MINUTE))

fun parseIsoDateTimeLocal(raw: String): Triple<Long?, Int, Int>? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val sepIndex = trimmed.indexOfFirst { it == 'T' || it == ' ' }
    if (sepIndex < 0) {
        val dateMillis = parseIsoDateToUtcMillis(trimmed) ?: return null
        return Triple(dateMillis, 0, 0)
    }
    val dateMillis = parseIsoDateToUtcMillis(trimmed.substring(0, sepIndex))
    val time = parseIsoTime(trimmed.substring(sepIndex + 1)) ?: (0 to 0)
    return if (dateMillis != null) Triple(dateMillis, time.first, time.second) else null
}

fun formatIsoDateTimeLocal(utcDateMillis: Long, hour: Int, minute: Int): String =
    "${formatUtcMillisToIsoDate(utcDateMillis)}T${formatIsoTime(hour, minute)}"

fun parseIsoMonth(raw: String): Pair<Int, Int>? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val parts = trimmed.split('-')
    if (parts.size < 2) return null
    val year = parts[0].toIntOrNull() ?: return null
    val month = parts[1].toIntOrNull() ?: return null
    if (year !in MIN_YEAR..MAX_YEAR || month !in 1..MAX_MONTH) return null
    return year to month
}

fun formatIsoMonth(year: Int, month: Int): String =
    String.format(Locale.US, "%04d-%02d", year.coerceIn(MIN_YEAR, MAX_YEAR), month.coerceIn(1, MAX_MONTH))

fun isoWeekCountInYear(year: Int): Int {
    val safeYear = year.coerceIn(MIN_YEAR, MAX_YEAR)
    return LocalDate.of(safeYear, ISO_YEAR_WEEK_ANCHOR_MONTH, ISO_YEAR_WEEK_ANCHOR_DAY)
        .get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
}

fun isoWeekDateRange(year: Int, week: Int): Pair<LocalDate, LocalDate> {
    val safeYear = year.coerceIn(MIN_YEAR, MAX_YEAR)
    val maxWeek = isoWeekCountInYear(safeYear)
    val safeWeek = week.coerceIn(1, maxWeek)
    val monday = LocalDate.of(safeYear, 1, JAN_ANCHOR_DAY)
        .with(IsoFields.WEEK_OF_WEEK_BASED_YEAR, safeWeek.toLong())
        .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return monday to monday.plusDays(DAYS_TO_SUNDAY)
}

fun parseIsoWeek(raw: String): Pair<Int, Int>? {
    val match = Regex("^(\\d{4})-[Ww](\\d{2})$").matchEntire(raw.trim()) ?: return null
    val year = match.groupValues[1].toIntOrNull() ?: return null
    val week = match.groupValues[2].toIntOrNull() ?: return null
    if (year !in MIN_YEAR..MAX_YEAR) return null
    val maxWeek = isoWeekCountInYear(year)
    if (week !in 1..maxWeek) return null
    return year to week
}

fun formatIsoWeek(year: Int, week: Int): String {
    val safeYear = year.coerceIn(MIN_YEAR, MAX_YEAR)
    val safeWeek = week.coerceIn(1, isoWeekCountInYear(safeYear))
    return String.format(Locale.US, "%04d-W%02d", safeYear, safeWeek)
}

fun isUtcDateWithinBounds(utcMillis: Long, minIso: String, maxIso: String): Boolean {
    val target = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()
    val minDate = parseIsoDateToUtcMillis(minIso)?.let {
        Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
    }
    val maxDate = parseIsoDateToUtcMillis(maxIso)?.let {
        Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
    }
    if (minDate != null && target.isBefore(minDate)) return false
    if (maxDate != null && target.isAfter(maxDate)) return false
    return true
}

fun isYearMonthWithinBounds(year: Int, month: Int, minIso: String, maxIso: String): Boolean {
    val target = runCatching { YearMonth.of(year, month) }.getOrNull() ?: return false
    val minYm = parseIsoMonth(minIso)?.let { YearMonth.of(it.first, it.second) }
    val maxYm = parseIsoMonth(maxIso)?.let { YearMonth.of(it.first, it.second) }
    if (minYm != null && target.isBefore(minYm)) return false
    if (maxYm != null && target.isAfter(maxYm)) return false
    return true
}

fun isIsoWeekWithinBounds(year: Int, week: Int, minIso: String, maxIso: String): Boolean {
    val key = year * WEEK_KEY_MULTIPLIER + week
    val minKey = parseIsoWeek(minIso)?.let { it.first * WEEK_KEY_MULTIPLIER + it.second }
    val maxKey = parseIsoWeek(maxIso)?.let { it.first * WEEK_KEY_MULTIPLIER + it.second }
    if (minKey != null && key < minKey) return false
    if (maxKey != null && key > maxKey) return false
    return true
}

fun normalizeHexColor(raw: String): String? {
    val cleaned = raw.trim().removePrefix("#")
    if (cleaned.length == SHORT_HEX_LENGTH && cleaned.all { it.isHexDigit() }) {
        val r = cleaned[0]
        val g = cleaned[1]
        val b = cleaned[2]
        return "#$r$r$g$g$b$b".lowercase(Locale.US)
    }
    if (cleaned.length == LONG_HEX_LENGTH && cleaned.all { it.isHexDigit() }) {
        return "#${cleaned.lowercase(Locale.US)}"
    }
    return null
}

private fun Char.isHexDigit(): Boolean =
    this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
