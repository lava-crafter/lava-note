package com.lavacrafter.notes.canvas.pdf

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

import android.net.Uri
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.NotePdfExporter
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.data.DocumentPageSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CanvasPdfExportSnapshot(
    val drawingData: DrawingData,
    val mathWidgets: List<MathWidget>,
    val pageLayout: PageLayout,
    val canvasConfig: CanvasConfig,
    val pageContents: List<PageContentData>,
    val imageObjects: List<ImageObjectData>,
    val noteContentFileStore: NoteContentFileStore?,
    val mathRenderConfig: MathRenderConfig = MathRenderConfig.Default,
    val pageSnapshotLoader: (suspend (PageSpec) -> DocumentPageSnapshot?)? = null,
)

internal class CanvasPdfExportController(
    private val noteId: Long,
    private val scope: CoroutineScope,
    private val noteDao: NoteDao,
    private val notePdfExporter: NotePdfExporter,
    private val compactNow: suspend () -> Unit,
    private val getExportSnapshot: () -> CanvasPdfExportSnapshot?,
) {
    fun loadDefaultFileName(onReady: (String) -> Unit): Job {
        return scope.launch {
            val noteTitle = withContext(Dispatchers.IO) {
                noteDao.getNoteById(noteId)?.title
            }
            onReady(defaultPdfExportFileName(noteTitle))
        }
    }

    fun openExportScreen(
        isExportInFlight: Boolean,
        onReady: (String) -> Unit,
    ): Job? {
        if (isExportInFlight) {
            return null
        }
        return loadDefaultFileName(onReady)
    }

    fun requestExportWithFilePicker(
        isExportInFlight: Boolean,
        fileName: String,
        options: NotePdfExportOptions,
        setPendingOptions: (NotePdfExportOptions) -> Unit,
        launchFilePicker: (String) -> Unit,
    ) {
        if (isExportInFlight) {
            return
        }
        setPendingOptions(options)
        launchFilePicker(fileName)
    }

    fun exportToUri(
        targetUri: Uri,
        options: NotePdfExportOptions?,
        onStarted: () -> Unit,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onFinished: () -> Unit,
    ): Job {
        return scope.launch {
            onStarted()
            try {
                compactNow()
                val snapshot = getExportSnapshot()
                    ?: throw IllegalStateException("Unable to resolve page layout for PDF export.")
                val exportOptions = options ?: NotePdfExportOptions(
                    pageIndices = snapshot.pageLayout.orderedPageSpecs().map { it.index }
                )

                withContext(Dispatchers.IO) {
                    notePdfExporter.exportToUri(
                        targetUri = targetUri,
                        noteId = noteId,
                        drawingData = snapshot.drawingData,
                        mathWidgets = snapshot.mathWidgets,
                        pageLayout = snapshot.pageLayout,
                        canvasConfig = snapshot.canvasConfig,
                        pageContents = snapshot.pageContents,
                        imageObjects = snapshot.imageObjects,
                        noteContentFileStore = snapshot.noteContentFileStore,
                        options = exportOptions,
                        mathRenderConfig = snapshot.mathRenderConfig,
                        pageSnapshotLoader = snapshot.pageSnapshotLoader,
                    )
                }
                onSuccess()
            } catch (throwable: Throwable) {
                if (throwable is java.util.concurrent.CancellationException) {
                    throw throwable
                }
                android.util.Log.e("CanvasScreen", "exportPdf failed noteId=$noteId", throwable)
                onError(throwable.message?.takeIf { it.isNotBlank() } ?: "Unable to export PDF.")
            } finally {
                onFinished()
            }
        }
    }
}
