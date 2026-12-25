// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun CanvasLifecyclePersistenceBridge(
    lifecycleOwner: LifecycleOwner,
    noteId: Long,
    exitNavigationInProgress: AtomicBoolean,
    persistenceScope: CoroutineScope,
    compactNow: () -> Job?,
    flushJournal: () -> Job,
    /** Redraws the note's preview if it is out of date, without holding up anything. */
    refreshStalePreview: () -> Unit = {},
    flushViewport: suspend () -> Unit = {},
    flushPendingShapeStrokes: (String) -> Unit,
    onNavigateBack: () -> Unit,
    backHandlerEnabled: Boolean = true,
) {
    BackHandler(enabled = backHandlerEnabled) {
        if (!exitNavigationInProgress.compareAndSet(false, true)) {
            return@BackHandler
        }
        persistenceScope.launchCanvasPersistenceWork {
            try {
                flushViewport()
                compactNow()?.join()
            } finally {
                onNavigateBack()
            }
        }
    }

    DisposableEffect(lifecycleOwner, noteId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                flushPendingShapeStrokes("lifecycle-${event.name}")
                persistenceScope.launchCanvasPersistenceWork {
                    flushViewport()
                    flushJournal().join()
                    if (event == Lifecycle.Event.ON_STOP) refreshStalePreview()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!exitNavigationInProgress.get()) {
                flushPendingShapeStrokes("dispose")
                persistenceScope.launchCanvasPersistenceWork {
                    flushViewport()
                    flushJournal().join()
                }
            }
        }
    }
}
