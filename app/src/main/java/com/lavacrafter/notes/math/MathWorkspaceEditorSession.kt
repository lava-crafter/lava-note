package com.lavacrafter.notes.math

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.MathPageStateStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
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
            val revision = ++nextPreviewRevision
            pendingPreview = PendingPreview(revision, generator)
            previewWaiters += PreviewWaiter(revision, completion)
            if (previewWriterActive) false else true.also { previewWriterActive = true }
        }
        if (shouldRunWriter) runPreviewWriter()
        return completion.await()
    }

    private suspend fun runPreviewWriter() = withContext(NonCancellable) {
        while (true) {
            val next = synchronized(previewStateLock) {
                pendingPreview.also {
                    pendingPreview = null
                    if (it == null) previewWriterActive = false
                }
            } ?: return@withContext
            val outcome = runCatching { next.generator() }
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
