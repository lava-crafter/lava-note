// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.view.MotionEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Profile-only source, also compiled into unit tests (never Debug/Release apps).
 * Generate real timestamped samples independently of UI delivery, like a touchscreen. Waiting
 * for each UI dispatch before generating the next sample stretches a 96 ms flick into a slow,
 * sparse pan under load. No timestamps are backdated and no navigation API is called here.
 */
internal suspend fun deliverProfileTimedPan(
    steps: Int,
    durationMs: Long,
    fromY: Float,
    toY: Float,
    fling: Boolean,
    create: (action: Int, y: Float) -> MotionEvent,
    consume: suspend (MotionEvent) -> Unit,
    producerDispatcher: CoroutineDispatcher = Dispatchers.Default,
) = coroutineScope {
    require(steps in 1..12)
    val events = Channel<MotionEvent>(Channel.UNLIMITED, onUndeliveredElement = { it.recycle() })
    val producer = launch(producerDispatcher) {
        try {
            repeat(steps) { index ->
                delay((durationMs.coerceAtLeast(1L) / steps).coerceAtLeast(1L))
                events.send(create(MotionEvent.ACTION_MOVE, fromY + (toY - fromY) * (index + 1) / steps))
            }
            if (!fling) delay(140L) // Preserve the ordinary-pan/rebound quiet release.
            events.send(create(MotionEvent.ACTION_UP, toY))
        } finally {
            events.close()
        }
    }
    try {
        for (event in events) {
            try { consume(event) } finally { event.recycle() }
        }
    } finally {
        producer.cancel()
        events.cancel()
    }
}
