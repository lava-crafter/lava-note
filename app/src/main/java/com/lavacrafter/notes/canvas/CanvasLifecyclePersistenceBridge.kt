package com.lavacrafter.notes.canvas

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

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
