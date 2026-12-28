// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** As long as a snackbar with [SnackbarDuration.Long]. */
internal const val QUESTION_TIMEOUT_MS = 10_000L

/**
 * Asks [question], whose only answer is [yes]. No answer counts as a no, but only after [timeoutMs] in a row
 * in which it could be answered: while it was shown and [inView], which is read as snapshot state.
 */
internal suspend fun SnackbarHostState.ask(question: String, yes: String, timeoutMs: Long, inView: () -> Boolean): Boolean = coroutineScope {
    val timeout = launch {
        snapshotFlow { currentSnackbarData?.takeIf { it.visuals.message == question && inView() } }.collectLatest { shown ->
            if (shown == null) return@collectLatest
            delay(timeoutMs)
            shown.dismiss()
        }
    }
    val answer = showSnackbar(question, yes, withDismissAction = true, duration = SnackbarDuration.Indefinite)
    timeout.cancel()
    answer == SnackbarResult.ActionPerformed
}
