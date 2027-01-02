// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.math

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Places a confirmed embed exactly once. Leaving the canvas during [prepare] keeps it pending, for the return.
 * From [consume] on it is no longer pending, and [place] runs to its end even if the canvas is left: pending
 * and written at the same time, it would be placed twice. A failure is not tried again.
 */
internal suspend fun <T> placePendingMathEmbed(
    prepare: suspend () -> T,
    consume: () -> Unit,
    place: suspend (T) -> Unit,
) {
    val prepared = try {
        prepare()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        consume()
        throw failure
    }
    currentCoroutineContext().ensureActive()
    consume()
    withContext(NonCancellable) { place(prepared) }
}
