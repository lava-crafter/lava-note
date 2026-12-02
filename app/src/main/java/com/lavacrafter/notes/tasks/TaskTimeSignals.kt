// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.lavacrafter.notes.tasks.domain.TaskTime
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

/** Midnight, wall-clock and zone changes are projection signals, never persisted task mutations. */
fun taskTimeSignals(context: Context, time: TaskTime): Flow<Unit> = callbackFlow {
    var midnight: Job? = null
    fun scheduleMidnight() {
        midnight?.cancel()
        midnight = launch {
            while (true) {
                val now = time.clock.instant()
                val next = now.atZone(time.zone()).toLocalDate().plusDays(1).atStartOfDay(time.zone()).toInstant()
                delay((next.toEpochMilli() - time.now()).coerceIn(1_000, 90_000_000))
                trySend(Unit)
            }
        }
    }
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { trySend(Unit); scheduleMidnight() }
    }
    ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
        addAction(Intent.ACTION_DATE_CHANGED); addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
    }, ContextCompat.RECEIVER_NOT_EXPORTED)
    scheduleMidnight()
    trySend(Unit)
    awaitClose { midnight?.cancel(); context.unregisterReceiver(receiver) }
}
