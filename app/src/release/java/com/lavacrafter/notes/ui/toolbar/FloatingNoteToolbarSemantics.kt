// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.ui.Modifier

/** Release builds intentionally expose no test-only drag state semantics. */
@Suppress("UNUSED_PARAMETER", "NOTHING_TO_INLINE")
internal inline fun Modifier.toolbarDraggingSemantics(isDragging: Boolean): Modifier = this
