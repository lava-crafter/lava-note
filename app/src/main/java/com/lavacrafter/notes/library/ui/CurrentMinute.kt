// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

private const val MINUTE_MILLIS = 60_000L

/** The time, read again every minute and when the app comes back, as long as it is [running]. */
@Composable
internal fun currentMinute(running: Boolean, clock: () -> Long = System::currentTimeMillis): State<Long> {
    val lifecycleOwner = LocalLifecycleOwner.current
    return produceState(clock(), running, lifecycleOwner) {
        if (running) lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = clock()
                delay(MINUTE_MILLIS)
            }
        }
    }
}
