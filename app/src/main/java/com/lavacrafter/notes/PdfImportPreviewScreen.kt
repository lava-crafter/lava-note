// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.recalculateWindowInsets
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.PdfImportPreviewUiState
import com.lavacrafter.notes.data.PdfImportPreview
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal const val PDF_IMPORT_PREVIEW_IMPORT_TAG = "pdf-import-preview-import"
internal const val PDF_IMPORT_PREVIEW_TOGGLE_ALL_TAG = "pdf-import-preview-toggle-all"
internal fun pdfImportPreviewPageTag(pageIndex: Int) = "pdf-import-preview-page-$pageIndex"

/** Widest thumbnail rendered, in pixels; a wider cell scales it up. */
private const val MAX_THUMBNAIL_WIDTH_PX = 720

/**
 * Lists every page of the PDF being imported with a checkbox on the right, all checked at first,
 * so the user can import only some of them. [state] is not [PdfImportPreviewUiState.Idle].
 * [onImport] gets the choice from the caller's state holder; [importing] disables it while an
 * import runs. Back cancels the whole import; [onSkip] (offered when several files were picked)
 * drops only the current file.
 */
@Composable
fun PdfImportPreviewScreen(
    state: PdfImportPreviewUiState,
    importing: Boolean,
    onTogglePage: (Int) -> Unit,
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    onImport: () -> Unit,
    onSkip: () -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler(enabled = !importing, onBack = onCancel)
    val ready = state as? PdfImportPreviewUiState.Ready
    val (fileIndex, fileCount) = when (state) {
        is PdfImportPreviewUiState.Loading -> state.fileIndex to state.fileCount
        is PdfImportPreviewUiState.Ready -> state.fileIndex to state.fileCount
        is PdfImportPreviewUiState.Failed -> state.fileIndex to state.fileCount
        PdfImportPreviewUiState.Idle -> 0 to 0
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // A workspace pane may not reach the edges of the window, so only pad for the bars that overlap this screen.
        Column(modifier = Modifier.fillMaxSize().recalculateWindowInsets().safeDrawingPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCancel, enabled = !importing) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.pdf_import_preview_back),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.pdf_import_preview_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = listOfNotNull(
                        ready?.preview?.displayName,
                        if (fileCount > 1) stringResource(R.string.pdf_import_preview_file_progress, fileIndex, fileCount) else null,
                    ).joinToString(" · ")
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (fileCount > 1) {
                    TextButton(onClick = onSkip, enabled = !importing) {
                        Text(stringResource(R.string.pdf_import_preview_skip))
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onImport,
                    enabled = !importing && ready != null && ready.selected.isNotEmpty(),
                    modifier = Modifier.testTag(PDF_IMPORT_PREVIEW_IMPORT_TAG),
                ) {
                    if (importing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.pdf_import_preview_import, ready?.selected?.size ?: 0))
                    }
                }
            }
            if (ready != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.pdf_import_preview_selected_count, ready.selected.size, ready.pageCount),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = if (ready.allSelected) onSelectNone else onSelectAll,
                        enabled = !importing,
                        modifier = Modifier.testTag(PDF_IMPORT_PREVIEW_TOGGLE_ALL_TAG),
                    ) {
                        Text(
                            stringResource(
                                if (ready.allSelected) R.string.pdf_import_preview_select_none else R.string.pdf_import_preview_select_all,
                            ),
                        )
                    }
                }
            }
            HorizontalDivider()

            when (state) {
                is PdfImportPreviewUiState.Ready -> PdfImportPageGrid(state, importing, onTogglePage)
                is PdfImportPreviewUiState.Failed -> CenteredMessage(stringResource(R.string.pdf_import_preview_failed))
                is PdfImportPreviewUiState.Loading,
                PdfImportPreviewUiState.Idle,
                -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.pdf_import_preview_loading))
                    }
                }
            }
        }
    }
}

@Composable
private fun CenteredMessage(text: String) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun PdfImportPageGrid(
    state: PdfImportPreviewUiState.Ready,
    importing: Boolean,
    onTogglePage: (Int) -> Unit,
) {
    val context = LocalContext.current
    val backend = remember { PdfiumBackend(context.applicationContext) }
    val handle = rememberPdfDocumentHandle(backend, state.preview)
    // One raster at a time: Pdfium serializes on the document anyway, and this keeps waiting
    // pages from each holding a bitmap.
    val renderMutex = remember(state.preview) { Mutex() }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 280.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(items = state.preview.pageSizes.indices.toList(), key = { it }) { pageIndex ->
            val selected = pageIndex in state.selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(pdfImportPreviewPageTag(pageIndex))
                    .toggleable(
                        value = selected,
                        enabled = !importing,
                        role = Role.Checkbox,
                        onValueChange = { onTogglePage(pageIndex) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PdfImportPageThumbnail(
                    backend = backend,
                    handle = handle,
                    renderMutex = renderMutex,
                    pageIndex = pageIndex,
                    pageSize = state.preview.pageSizes[pageIndex],
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (selected) 1f else 0.4f),
                )
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    Checkbox(checked = selected, onCheckedChange = null, enabled = !importing)
                    Text(
                        text = (pageIndex + 1).toString(),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

/** The preview's document, opened off the main thread and closed when the screen leaves it. */
@Composable
private fun rememberPdfDocumentHandle(backend: PdfiumBackend, preview: PdfImportPreview): PdfiumDocumentHandle? {
    val handle by produceState<PdfiumDocumentHandle?>(initialValue = null, preview) {
        // Not cancellable, so an opened document is always either kept or closed here.
        val opened = withContext(Dispatchers.IO + NonCancellable) {
            runCatching { backend.openDocument(preview.file) }.getOrNull()
        }
        value = opened
        awaitDispose { opened?.close() }
    }
    return handle
}

@Composable
private fun PdfImportPageThumbnail(
    backend: PdfiumBackend,
    handle: PdfiumDocumentHandle?,
    renderMutex: Mutex,
    pageIndex: Int,
    pageSize: PdfSourcePageSize,
    modifier: Modifier,
) {
    // Extreme page shapes still get a usable cell.
    val aspectRatio = (pageSize.width / pageSize.height).coerceIn(0.2f, 5f)
    BoxWithConstraints(
        modifier = modifier
            .aspectRatio(aspectRatio)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White)
            .border(1.dp, Color(0xFFBDBDBD), RoundedCornerShape(2.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }.coerceIn(1, MAX_THUMBNAIL_WIDTH_PX)
        val bitmap by produceState<Bitmap?>(initialValue = null, handle, pageIndex, widthPx) {
            val document = handle ?: return@produceState
            val producerJob = currentCoroutineContext()[Job]
            val scale = widthPx / pageSize.width
            val heightPx = (pageSize.height * scale).roundToInt().coerceAtLeast(1)
            val result = renderMutex.withLock {
                withContext(Dispatchers.IO) {
                    backend.renderPage(
                        handle = document,
                        pageIndex = pageIndex,
                        widthPx = widthPx,
                        heightPx = heightPx,
                        renderScale = scale,
                        isCanceled = { producerJob?.isActive == false },
                    )
                }
            }
            val rendered = (result as? PdfBackendRenderResult.Success)?.bitmap ?: return@produceState
            if (producerJob?.isActive == false) {
                rendered.recycle()
                return@produceState
            }
            value = rendered
        }
        // The bitmap this effect was keyed on: reading the state in onDispose would see the next one.
        val shownBitmap = bitmap
        DisposableEffect(shownBitmap) {
            onDispose { shownBitmap?.takeIf { !it.isRecycled }?.recycle() }
        }
        if (shownBitmap == null) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            Image(
                bitmap = shownBitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.pdf_import_preview_page_description, pageIndex + 1),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
