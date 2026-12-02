// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

/** Bound non-suspending native construction after cancellation without changing row order. */
internal inline fun <T, R : Any> rebuildCancellablePageRows(
    rows: List<T>, destination: MutableList<R>, checkActive: () -> Unit, rebuild: (T) -> R?,
) {
    checkActive()
    rows.forEachIndexed { index, row ->
        if (index % 32 == 0) checkActive()
        rebuild(row)?.let(destination::add)
    }
    checkActive()
}
