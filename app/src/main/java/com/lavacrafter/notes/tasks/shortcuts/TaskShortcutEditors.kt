// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.shortcuts

import androidx.compose.runtime.staticCompositionLocalOf
import com.lavacrafter.notes.tasks.editor.TaskEditorViewModel

internal class TaskShortcutEditors {
    val active = mutableSetOf<TaskEditorViewModel>()
    suspend fun flush() { active.toList().forEach { it.flushPending() } }
}

internal val LocalTaskShortcutEditors = staticCompositionLocalOf<TaskShortcutEditors?> { null }
