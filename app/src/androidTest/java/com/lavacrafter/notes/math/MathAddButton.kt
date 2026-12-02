// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag

/**
 * The creation form's Add button stays enabled (a tap that cannot create marks what is missing), so
 * "the inputs are ready" is its state description, not its enabled state.
 */
fun SemanticsNodeInteractionsProvider.mathAddReady(): Boolean =
    onAllNodes(hasTestTag("math_create") and hasStateDescription("ready")).fetchSemanticsNodes().isNotEmpty()
