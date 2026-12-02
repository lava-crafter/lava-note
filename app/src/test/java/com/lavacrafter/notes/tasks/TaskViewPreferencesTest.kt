// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskViewPreferencesTest {
    @Test fun defaultsAreIndependentAndPerBoardViewsRetainGroupConfiguration() {
        val first = TaskViewPreferences(selectedBoardId = "board-a", boards = mapOf(
            "board-a" to TaskViewPreference(TaskViewMode.GROUPED, "category"),
            "board-b" to TaskViewPreference(TaskViewMode.TRASH),
        ))

        assertEquals("board-a", first.selectedBoardId)
        assertEquals(TaskViewPreference(TaskViewMode.GROUPED, "category"), first.boards["board-a"])
        assertEquals(TaskViewPreference(TaskViewMode.TRASH), first.boards["board-b"])
        assertEquals(TaskViewPreferences(), TaskViewPreferences())
    }
}
