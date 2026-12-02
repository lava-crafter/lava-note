// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.TaskTag

private val tagPalette = listOf(0xFF0969DA, 0xFF1A7F37, 0xFF8250DF, 0xFFBF3989, 0xFFBC4C00, 0xFF9A6700, 0xFF0E7C86, 0xFFCF222E)

internal fun taskTagColor(tag: TaskTag): Color {
    val explicit = tag.color?.let { runCatching { android.graphics.Color.parseColor(it.trim()) }.getOrNull() }
    return explicit?.let(::Color) ?: Color(tagPalette[Math.floorMod(tag.id.hashCode(), tagPalette.size)])
}

@Composable
internal fun TaskTagLabel(tag: TaskTag) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(taskTagColor(tag), CircleShape))
        Text(tag.name + if (tag.enabled) "" else " · " + stringResource(R.string.task_browser_disabled),
            style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun TaskTagChip(tag: TaskTag) {
    val color = taskTagColor(tag)
    Surface(color = color.copy(alpha = .14f), contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, color.copy(alpha = .65f)), shape = RoundedCornerShape(12.dp),
        modifier = Modifier.testTag("task-tag:${tag.id}")) {
        Box(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) { TaskTagLabel(tag) }
    }
}
