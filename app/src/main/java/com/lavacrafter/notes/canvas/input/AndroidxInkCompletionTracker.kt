// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import androidx.ink.authoring.InProgressStrokeId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal enum class AndroidxInkCompletionStage {
    ActiveInput,
    AwaitingFinishedStroke,
    AwaitingHistoryVisibility,
    Failed,
}

internal data class AndroidxInkCompletionFailure(
    val inkId: InProgressStrokeId,
    val strokeId: Int?,
    val stage: AndroidxInkCompletionStage,
    val reason: String,
    val cause: Throwable? = null,
)

/**
 * Realtime-side lifecycle state for strokes still owned by AndroidX Ink.
 *
 * Failed entries remain observable and retain their realtime geometry, but stop blocking document
 * mutations so an unrecoverable SDK failure cannot permanently trap navigation.
 */
internal class AndroidxInkCompletionTracker {
    private data class Entry(
        val strokeId: Int?,
        val stage: AndroidxInkCompletionStage,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<InProgressStrokeId, Entry>()
    private val failures = LinkedHashMap<InProgressStrokeId, AndroidxInkCompletionFailure>()
    private val mutationSafe = MutableStateFlow(true)

    val hasPendingAndroidxInkCompletion: Boolean
        get() = synchronized(lock) { entries.isNotEmpty() }

    val hasBlockingAndroidxInkCompletion: Boolean
        get() = synchronized(lock) { entries.values.any { it.stage != AndroidxInkCompletionStage.Failed } }

    val currentFailure: AndroidxInkCompletionFailure?
        get() = synchronized(lock) { failures.values.lastOrNull() }

    fun markActive(inkId: InProgressStrokeId, strokeId: Int) {
        update(inkId, strokeId, AndroidxInkCompletionStage.ActiveInput, clearFailure = true)
    }

    fun markAwaitingFinishedStroke(inkId: InProgressStrokeId, strokeId: Int?) {
        update(inkId, strokeId, AndroidxInkCompletionStage.AwaitingFinishedStroke, clearFailure = true)
    }

    fun markAwaitingHistoryVisibility(inkId: InProgressStrokeId, strokeId: Int?) {
        update(inkId, strokeId, AndroidxInkCompletionStage.AwaitingHistoryVisibility, clearFailure = true)
    }

    fun markFailed(
        inkId: InProgressStrokeId,
        strokeId: Int?,
        reason: String,
        cause: Throwable? = null,
    ) {
        synchronized(lock) {
            entries[inkId] = Entry(strokeId = strokeId, stage = AndroidxInkCompletionStage.Failed)
            failures[inkId] = AndroidxInkCompletionFailure(
                inkId = inkId,
                strokeId = strokeId,
                stage = AndroidxInkCompletionStage.Failed,
                reason = reason,
                cause = cause,
            )
            publishMutationSafetyLocked()
        }
    }

    fun complete(inkId: InProgressStrokeId, clearFailure: Boolean = true) {
        synchronized(lock) {
            entries.remove(inkId)
            if (clearFailure) {
                failures.remove(inkId)
            }
            publishMutationSafetyLocked()
        }
    }

    fun clearAll() {
        synchronized(lock) {
            entries.clear()
            failures.clear()
            publishMutationSafetyLocked()
        }
    }

    suspend fun awaitMutationSafe() {
        mutationSafe.first { it }
    }

    private fun update(
        inkId: InProgressStrokeId,
        strokeId: Int?,
        stage: AndroidxInkCompletionStage,
        clearFailure: Boolean,
    ) {
        synchronized(lock) {
            entries[inkId] = Entry(strokeId = strokeId, stage = stage)
            if (clearFailure) {
                failures.remove(inkId)
            }
            publishMutationSafetyLocked()
        }
    }

    private fun publishMutationSafetyLocked() {
        mutationSafe.value = entries.values.none { it.stage != AndroidxInkCompletionStage.Failed }
    }
}
