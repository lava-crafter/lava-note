// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.MathPageStateStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Shared page content and latest-wins preview generation. */
@Stable
internal class MathWorkspaceEditorSession {
    val widgets = mutableStateListOf<MathWidget>()
    private val loadMutex = Mutex()
    private val previewStateLock = Any()
    private var loaded = false
    val isLoaded: Boolean get() = loaded
    private var saveSession: MathPageStateStore.PageSession? = null

    fun pageSaveSession(store: MathPageStateStore, noteId: Long, workspaceId: Long, pageId: Long): MathPageStateStore.PageSession =
        saveSession ?: store.pageSession(noteId, workspaceId, pageId).also { saveSession = it }

    private var nextPreviewRevision = 0L
    private var previewWriterActive = false
    private var pendingPreview: PendingPreview? = null
    private val previewWaiters = mutableListOf<PreviewWaiter>()
    private var previewRetired = false
    private var previewWriterJob: Job? = null

    private data class PendingPreview(
        val revision: Long,
        val generator: suspend () -> NotePreviewGenerationResult,
    )

    private data class PreviewWaiter(
        val revision: Long,
        val completion: CompletableDeferred<NotePreviewGenerationResult>,
    )

    suspend fun loadOnce(loader: suspend () -> List<MathWidget>): List<MathWidget> = loadMutex.withLock {
        if (!loaded) {
            widgets.clear()
            widgets.addAll(loader())
            loaded = true
        }
        widgets.toList()
    }

    /** Coalesces preview requests and publishes a result only after the latest request completes. */
    suspend fun refreshPreviewLatest(
        generator: suspend () -> NotePreviewGenerationResult,
    ): NotePreviewGenerationResult {
        val completion = CompletableDeferred<NotePreviewGenerationResult>()
        val shouldRunWriter = synchronized(previewStateLock) {
            checkPreviewOpen()
            val revision = ++nextPreviewRevision
            pendingPreview = PendingPreview(revision, generator)
            previewWaiters += PreviewWaiter(revision, completion)
            if (previewWriterActive) false else true.also { previewWriterActive = true }
        }
        if (shouldRunWriter) runPreviewWriter()
        return completion.await()
    }

    /** Stop disposable preview work only. Started durable content writes remain independent. */
    fun retirePreview() {
        val (job, waiters) = synchronized(previewStateLock) {
            previewRetired = true
            pendingPreview = null
            previewWriterJob to previewWaiters.toList().also { previewWaiters.clear() }
        }
        val reason = CancellationException("Math preview owner retired")
        // No cancellation callback runs under previewStateLock.
        job?.cancel(reason)
        waiters.forEach { it.completion.completeExceptionally(reason) }
    }

    private fun checkPreviewOpen() {
        if (previewRetired) throw CancellationException("Math preview owner retired")
    }

    private suspend fun runPreviewWriter() = withContext(NonCancellable) {
        try {
            // The writer survives an individual pane's disposal, but NOT the shared note owner.
            coroutineScope {
                val job = currentCoroutineContext().job
                synchronized(previewStateLock) {
                    checkPreviewOpen()
                    previewWriterJob = job
                }
                try { drainPreviewWriter() } finally {
                    synchronized(previewStateLock) {
                        if (previewWriterJob === job) previewWriterJob = null
                    }
                }
            }
        } catch (failure: Throwable) {
            val waiters = synchronized(previewStateLock) {
                pendingPreview = null
                previewWriterActive = false
                previewWaiters.toList().also { previewWaiters.clear() }
            }
            waiters.forEach { it.completion.completeExceptionally(failure) }
            throw failure
        }
    }

    private suspend fun drainPreviewWriter() {
        while (true) {
            val next = synchronized(previewStateLock) {
                checkPreviewOpen()
                pendingPreview.also {
                    pendingPreview = null
                    if (it == null) previewWriterActive = false
                }
            } ?: return
            val outcome = runCatching { next.generator() }
            outcome.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            val completions = synchronized(previewStateLock) {
                if (pendingPreview != null) {
                    emptyList()
                } else {
                    previewWaiters.filter { it.revision <= next.revision }.also(previewWaiters::removeAll)
                }
            }
            completions.forEach { waiter ->
                outcome.fold(
                    onSuccess = waiter.completion::complete,
                    onFailure = waiter.completion::completeExceptionally,
                )
            }
        }
    }
}

@Stable
internal class MathPaneViewportState {
    var scale by mutableStateOf(-1f)
    var offsetX by mutableStateOf(0f)
    var offsetY by mutableStateOf(0f)
}
