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

import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.manager.Stroke
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class CanvasPersistenceController(
    private val noteId: Long,
    private val persistenceScope: CoroutineScope,
    private val contentRepository: DocumentSource,
    private val onPreviewPathUpdated: (String?) -> Unit,
    private val currentBranchId: () -> String,
    private val currentActiveStrokeId: () -> Int?,
    private val finishActiveStrokeForCompaction: () -> Stroke?,
    private val snapshotCurrentStrokes: () -> List<Stroke>,
) {
    val pendingOperationCount = AtomicInteger(0)
    val exitNavigationInProgress = AtomicBoolean(false)

    private val persistenceQueue = PersistenceQueue(persistenceScope)
    private val compactInFlight = AtomicBoolean(false)
    private val compactJobRef = AtomicReference<Job?>(null)

    fun persistChanges(label: String, block: suspend () -> Unit): Job {
        return persistenceQueue.enqueue {
            try {
                block()
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.e("CanvasScreen", "$label failed", t)
            }
        }
    }

    fun recordPendingOperation() {
        pendingOperationCount.incrementAndGet()
    }

    fun persistSelectionMutation(removedIds: List<Int> = emptyList(), addedStrokes: List<Stroke> = emptyList()) {
        if (removedIds.isEmpty() && addedStrokes.isEmpty()) {
            return
        }
        val branchId = currentBranchId()
        persistChanges("selection mutation noteId=$noteId") {
            if (removedIds.isNotEmpty()) {
                contentRepository.appendRemoveMany(noteId, branchId, removedIds)
                recordPendingOperation()
            }
            for (stroke in addedStrokes) {
                contentRepository.appendAdd(noteId, branchId, stroke)
                recordPendingOperation()
            }
            if (pendingOperationCount.get() >= 50) {
                compactNow()
            }
        }
    }

    fun setPendingOperationCount(value: Int) {
        pendingOperationCount.set(value)
    }

    fun flush(): Job {
        return persistenceQueue.flush()
    }

    suspend fun flushForBranchMutation() {
        compactNow()?.join()
        flush().join()
    }

    fun compactNow(): Job? {
        compactJobRef.get()?.takeIf { it.isActive }?.let { return it }
        if (!compactInFlight.compareAndSet(false, true)) {
            return compactJobRef.get()?.takeIf { it.isActive }
        }
        if (currentActiveStrokeId() == null && pendingOperationCount.get() == 0) {
            compactInFlight.set(false)
            return compactJobRef.get()?.takeIf { it.isActive }
        }

        val branchId = currentBranchId()
        val unfinishedStroke = finishActiveStrokeForCompaction()
        val currentStrokes = snapshotCurrentStrokes()
        val job = persistChanges("compact noteId=$noteId") {
            var compactSucceeded = false
            try {
                unfinishedStroke?.let { stroke ->
                    contentRepository.appendAdd(noteId, branchId, stroke)
                    recordPendingOperation()
                }
                val previewPath = contentRepository.compact(noteId, branchId, currentStrokes)
                compactSucceeded = true
                onPreviewPathUpdated(previewPath)
            } finally {
                if (compactSucceeded) {
                    pendingOperationCount.set(0)
                }
                compactInFlight.set(false)
            }
        }
        compactJobRef.set(job)
        return job
    }
}
