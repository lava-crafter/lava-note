// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics

/** Debug-only state exposed on the existing floating-toolbar test node. */
internal val ToolbarDraggingSemanticsKey = SemanticsPropertyKey<Boolean>("ToolbarDragging")

private var SemanticsPropertyReceiver.toolbarDragging by ToolbarDraggingSemanticsKey

internal fun Modifier.toolbarDraggingSemantics(isDragging: Boolean): Modifier =
    semantics { toolbarDragging = isDragging }
