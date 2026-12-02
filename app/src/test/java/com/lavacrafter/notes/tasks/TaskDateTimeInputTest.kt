// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.lavacrafter.notes.tasks.editor.ui.*
import com.lavacrafter.notes.tasks.domain.TaskTime
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class TaskDateTimeInputTest {
    private fun value(text: String, cursor: Int = text.length) = TextFieldValue(text, TextRange(cursor))
    @Test fun continuousDigitsAndPasteInsertHyphensWithoutMovingCursorToEnd() {
        val pasted = formatTaskDateEdit(value(""), value("20261014"))
        assertEquals("2026-10-14", pasted.text); assertEquals(TextRange(10), pasted.selection)
        assertEquals("2026-", formatTaskDateEdit(value("2026"), value("2026-")).text)
        assertEquals("2026-10-", formatTaskDateEdit(value("2026-10"), value("2026-10-")).text)
        assertEquals("2026-1", formatTaskDateEdit(value("2026"), value("20261")).text)
        val middle = formatTaskDateEdit(value("2026-10-14", 6), value("2026-12-14", 7))
        assertEquals("2026-12-14", middle.text); assertEquals(TextRange(7), middle.selection)
        val range = formatTaskDateEdit(value(""), TextFieldValue("20261014", TextRange(4, 6)))
        assertEquals(TextRange(4, 7), range.selection)
    }
    @Test fun separatorBackspaceAndForwardDeleteMakeProgressAndInvalidInputIsRetained() {
        assertEquals("2021-0", formatTaskDateEdit(value("2026-10", 5), value("202610", 4)).text)
        assertEquals("2026-0", formatTaskDateEdit(value("2026-10", 4), value("202610", 4)).text)
        assertEquals("", formatTaskDateEdit(value("2026-10-14"), value("")).text)
        val invalid = value("2026-date")
        assertEquals(invalid, formatTaskDateEdit(value("2026-"), invalid))
        val long = value("202610141")
        assertEquals(long, formatTaskDateEdit(value("2026-10-14"), long))
    }
    @Test fun calendarUsesUtcCalendarDateAndDateOnlyTaskKeepsLocalDateAcrossDstAndZones() {
        listOf("2026-03-08", "2026-11-01", "2028-02-29").forEach { text ->
            val day = LocalDate.parse(text)
            assertEquals(day, pickerDate(pickerMillis(day)))
            listOf("America/Halifax", "Pacific/Kiritimati", "America/Los_Angeles").forEach { zone ->
                val time = TaskTime(Clock.systemUTC()) { ZoneId.of(zone) }
                assertEquals(day, time.dateOf(time.input(pickerDate(pickerMillis(day)))))
            }
        }
    }
}
