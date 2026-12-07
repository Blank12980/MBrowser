package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class WebPromptModelsTest {

    @Test
    fun flattenWebChoicesHandlesGroupsDisabledPropagationAndSeparators() {
        val choices = listOf(
            WebChoiceOption(id = "sep-lead", label = "", separator = true),
            WebChoiceOption(id = "ru", label = "Россия", selected = true),
            WebChoiceOption(id = "sep-1", label = "", separator = true),
            WebChoiceOption(id = "sep-2", label = "", separator = true),
            WebChoiceOption(
                id = "grp-docs",
                label = "Документы",
                disabled = false,
                isGroup = true,
                children = listOf(
                    WebChoiceOption(id = "passport", label = "Паспорт"),
                    WebChoiceOption(id = "license", label = "Водительское удостоверение", disabled = true),
                ),
            ),
            WebChoiceOption(
                id = "grp-archived",
                label = "Архив",
                disabled = true,
                isGroup = true,
                children = listOf(
                    WebChoiceOption(id = "old-id", label = "Старое удостоверение", disabled = false),
                ),
            ),
            WebChoiceOption(id = "sep-trail", label = "", separator = true),
        )

        val flat = flattenWebChoices(choices)
        assertEquals(
            listOf(
                FlatWebChoiceRow.Option(id = "ru", label = "Россия", disabled = false, selected = true, indented = false),
                FlatWebChoiceRow.Separator,
                FlatWebChoiceRow.GroupHeader(label = "Документы", disabled = false),
                FlatWebChoiceRow.Option(id = "passport", label = "Паспорт", disabled = false, selected = false, indented = true),
                FlatWebChoiceRow.Option(id = "license", label = "Водительское удостоверение", disabled = true, selected = false, indented = true),
                FlatWebChoiceRow.GroupHeader(label = "Архив", disabled = true),
                FlatWebChoiceRow.Option(id = "old-id", label = "Старое удостоверение", disabled = true, selected = false, indented = true),
            ),
            flat,
        )
        assertEquals(4, countSelectableWebChoices(choices))
        assertEquals(setOf("ru"), collectInitiallySelectedChoiceIds(choices))
    }

    @Test
    fun filterWebChoicesSupportsCaseInsensitiveLatinAndCyrillicWithGroups() {
        val choices = listOf(
            WebChoiceOption(
                id = "eu",
                label = "Европа",
                isGroup = true,
                children = listOf(
                    WebChoiceOption(id = "de", label = "Германия (Germany)"),
                    WebChoiceOption(id = "fr", label = "Франция (France)"),
                ),
            ),
            WebChoiceOption(id = "sep", label = "", separator = true),
            WebChoiceOption(
                id = "asia",
                label = "Азия",
                isGroup = true,
                children = listOf(
                    WebChoiceOption(id = "jp", label = "Япония (Japan)"),
                ),
            ),
        )

        val emptyQuery = filterWebChoices(choices, "   ")
        assertEquals(flattenWebChoices(choices), emptyQuery)

        val cyrillicChildMatch = filterWebChoices(choices, "франц")
        assertEquals(
            listOf(
                FlatWebChoiceRow.GroupHeader(label = "Европа", disabled = false),
                FlatWebChoiceRow.Option(id = "fr", label = "Франция (France)", disabled = false, selected = false, indented = true),
            ),
            cyrillicChildMatch,
        )

        val latinChildMatch = filterWebChoices(choices, "JAPAN")
        assertEquals(
            listOf(
                FlatWebChoiceRow.GroupHeader(label = "Азия", disabled = false),
                FlatWebChoiceRow.Option(id = "jp", label = "Япония (Japan)", disabled = false, selected = false, indented = true),
            ),
            latinChildMatch,
        )

        val groupHeaderMatch = filterWebChoices(choices, "европа")
        assertEquals(
            listOf(
                FlatWebChoiceRow.GroupHeader(label = "Европа", disabled = false),
                FlatWebChoiceRow.Option(id = "de", label = "Германия (Germany)", disabled = false, selected = false, indented = true),
                FlatWebChoiceRow.Option(id = "fr", label = "Франция (France)", disabled = false, selected = false, indented = true),
            ),
            groupHeaderMatch,
        )

        assertTrue(filterWebChoices(choices, "Антарктида").isEmpty())
    }

    @Test
    fun isoDateAndTimeRoundTripsUseUtcWithoutDayShift() {
        val millis = parseIsoDateToUtcMillis("2026-03-15")
        val expectedMillis = LocalDate.of(2026, 3, 15).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(expectedMillis, millis)
        assertEquals("2026-03-15", formatUtcMillisToIsoDate(millis!!))
        assertNull(parseIsoDateToUtcMillis("not-a-date"))

        assertEquals(9 to 5, parseIsoTime("09:05:30"))
        assertEquals("09:05", formatIsoTime(9, 5))
        assertNull(parseIsoTime("25:99"))

        val dt = parseIsoDateTimeLocal("2026-12-03T18:45")
        assertEquals(
            Triple(LocalDate.of(2026, 12, 3).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), 18, 45),
            dt,
        )
        assertEquals("2026-12-03T18:45", formatIsoDateTimeLocal(dt!!.first!!, dt.second, dt.third))

        assertTrue(isUtcDateWithinBounds(expectedMillis, "2026-03-01", "2026-03-31"))
        assertTrue(isUtcDateWithinBounds(expectedMillis, "2026-03-15T00:00", "2026-03-15T23:59"))
        assertFalse(isUtcDateWithinBounds(expectedMillis, "2026-03-16", ""))
        assertFalse(isUtcDateWithinBounds(expectedMillis, "", "2026-03-14"))
    }

    @Test
    fun isoMonthAndWeekHelpersHandle53WeekYearsAndBounds() {
        assertEquals(2026 to 7, parseIsoMonth("2026-07"))
        assertEquals("2026-07", formatIsoMonth(2026, 7))
        assertNull(parseIsoMonth("2026-13"))
        assertTrue(isYearMonthWithinBounds(2026, 7, "2026-01", "2026-12"))
        assertFalse(isYearMonthWithinBounds(2025, 12, "2026-01", "2026-12"))

        // 2020 and 2026 have 53 ISO weeks; 2025 has 52 ISO weeks.
        assertEquals(53, isoWeekCountInYear(2020))
        assertEquals(52, isoWeekCountInYear(2025))
        assertEquals(53, isoWeekCountInYear(2026))

        assertEquals(2026 to 53, parseIsoWeek("2026-W53"))
        assertNull(parseIsoWeek("2025-W53"))
        assertEquals("2026-W04", formatIsoWeek(2026, 4))

        val (mon, sun) = isoWeekDateRange(2026, 1)
        assertEquals(LocalDate.of(2025, 12, 29), mon)
        assertEquals(LocalDate.of(2026, 1, 4), sun)

        assertTrue(isIsoWeekWithinBounds(2026, 10, "2026-W05", "2026-W20"))
        assertFalse(isIsoWeekWithinBounds(2026, 4, "2026-W05", "2026-W20"))
    }

    @Test
    fun normalizeHexColorParsesValidFormatsAndRejectsInvalid() {
        assertEquals("#155b5d", normalizeHexColor("#155B5D"))
        assertEquals("#155b5d", normalizeHexColor("155b5d"))
        assertEquals("#aabbcc", normalizeHexColor("#AbC"))
        assertEquals("#ff0099", normalizeHexColor(" F09 "))
        assertNull(normalizeHexColor("#12345"))
        assertNull(normalizeHexColor("#gggggg"))
        assertNull(normalizeHexColor(""))
    }
}
