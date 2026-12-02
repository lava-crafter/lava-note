// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.ui.graphics.Color
import com.lavacrafter.notes.tasks.domain.TaskTag
import com.lavacrafter.notes.tasks.ui.taskTagColor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskTagColorTest {
    @Test fun fallbackIsStableAcrossRenamingDisablingAndReconstruction() {
        val original = TaskTag("tag-stable", "group", "Before")
        assertEquals(taskTagColor(original), taskTagColor(original.copy(name = "After", enabled = false)))
        assertEquals(taskTagColor(original), taskTagColor(TaskTag(original.id, "other-group", "Reopened")))
        assertTrue((0..20).map { taskTagColor(original.copy(id = "tag-$it")) }.distinct().size > 4)
    }

    @Test fun explicitColorsWinAndInvalidColorsUseStableFallback() {
        val original = TaskTag("tag-stable", "group", "Tag")
        assertEquals(Color(0xFF123ABC), taskTagColor(original.copy(color = "#123ABC")))
        assertEquals(Color.Red, taskTagColor(original.copy(color = "red")))
        assertEquals(taskTagColor(original), taskTagColor(original.copy(color = "invalid")))
    }
}
