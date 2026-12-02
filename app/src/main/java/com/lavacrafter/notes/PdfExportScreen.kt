// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.Bitmap
import android.graphics.Canvas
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

private const val MIN_CUSTOM_DPI = 72
private const val MAX_CUSTOM_DPI = 1200

@Stable
class PdfExportScreenState(
    defaultFileName: String,
    private val blankFileNameFallback: String,
) {
    var pageSelectionInput by mutableStateOf("all")
    var fileNameInput by mutableStateOf(defaultFileName)
    var selectedDpiPreset by mutableStateOf(PdfExportDpiPreset.DPI_300)
    var customDpiEnabled by mutableStateOf(false)
    var customDpiInput by mutableStateOf(PdfExportDpiPreset.DPI_300.dpi.toString())
    var colorMode by mutableStateOf(PdfExportColorMode.COLOR)

    fun resolvedFileName(): String {
        val trimmed = fileNameInput.trim().ifBlank { blankFileNameFallback }
        return if (trimmed.endsWith(".pdf", ignoreCase = true)) trimmed else "$trimmed.pdf"
    }

    fun resolvedDpi(): Int? {
        if (!customDpiEnabled) return selectedDpiPreset.dpi
        return customDpiInput.trim().toIntOrNull()?.takeIf { it in MIN_CUSTOM_DPI..MAX_CUSTOM_DPI }
    }
}

@Composable
fun PdfExportScreen(
    noteId: Long,
    defaultFileName: String,
    drawingData: DrawingData,
    mathWidgets: List<com.lavacrafter.notes.math.MathWidget>,
    pageLayout: PageLayout,
    canvasConfig: CanvasConfig,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    noteContentFileStore: NoteContentFileStore?,
    mathRenderConfig: MathRenderConfig,
    exporting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String, NotePdfExportOptions) -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val blankFileNameFallback = stringResource(R.string.canvas_pdf_default_file_name)
    val state = remember(defaultFileName, blankFileNameFallback) {
        PdfExportScreenState(defaultFileName, blankFileNameFallback)
    }
    val pageSelectionResult = parsePdfPageSelection(state.pageSelectionInput, pageLayout.pageCount)
    val pageSelectionError = pageSelectionResult.exceptionOrNull()?.let {
        stringResource(R.string.canvas_pdf_invalid_page_selection)
    }
    val dpi = state.resolvedDpi()
    val dpiError = if (dpi == null) {
        stringResource(R.string.canvas_pdf_dpi_error, MIN_CUSTOM_DPI, MAX_CUSTOM_DPI)
    } else {
        null
    }
    val canExport = !exporting && pageSelectionResult.isSuccess && dpi != null && state.resolvedFileName().isNotBlank()

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss, enabled = !exporting) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.canvas_pdf_export_back),
                    )
                }
                Text(
                    text = stringResource(R.string.canvas_pdf_export_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss, enabled = !exporting) {
                    Text(stringResource(R.string.canvas_cancel))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    enabled = canExport,
                    onClick = {
                        val selectedPages = pageSelectionResult.getOrThrow().pageIndices
                        onConfirm(
                            state.resolvedFileName(),
                            NotePdfExportOptions(
                                pageIndices = selectedPages,
                                dpi = dpi ?: PdfExportDpiPreset.DPI_300.dpi,
                                colorMode = state.colorMode,
                            )
                        )
                    },
                ) {
                    if (exporting) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.canvas_pdf_export))
                    }
                }
            }
            HorizontalDivider()

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val compact = maxWidth < 840.dp
                if (compact) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        item {
                            // The LazyColumn already scrolls; a nested verticalScroll gets an infinite height and throws.
                            PdfExportForm(
                                scrollable = false,
                                state = state,
                                pageCount = pageLayout.pageCount,
                                pageSelectionResult = pageSelectionResult.getOrNull(),
                                pageSelectionError = pageSelectionError,
                                dpiError = dpiError,
                            )
                        }
                        item {
                            Text(
                                stringResource(R.string.canvas_pdf_preview),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        items(
                            items = pageSelectionResult.getOrNull()?.pageIndices ?: emptyList(),
                            key = { pageIndex -> pageIndex },
                        ) { pageIndex ->
                            pageLayout.pageSpec(pageIndex)?.let { pageSpec ->
                                PdfExportPreviewPage(
                                    noteId = noteId,
                                    drawingData = drawingData,
                                    mathWidgets = mathWidgets,
                                    pageLayout = pageLayout,
                                    pageSpec = pageSpec,
                                    canvasConfig = canvasConfig,
                                    pageContents = pageContents,
                                    imageObjects = imageObjects,
                                    noteContentFileStore = noteContentFileStore,
                                    colorMode = state.colorMode,
                                    mathRenderConfig = mathRenderConfig,
                                    labelColor = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                } else {
                    Row(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .widthIn(min = 320.dp, max = 420.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(16.dp),
                        ) {
                            PdfExportForm(
                                modifier = Modifier.fillMaxSize(),
                                state = state,
                                pageCount = pageLayout.pageCount,
                                pageSelectionResult = pageSelectionResult.getOrNull(),
                                pageSelectionError = pageSelectionError,
                                dpiError = dpiError,
                            )
                        }
                        PdfExportPreviewList(
                            modifier = Modifier.weight(1f),
                            noteId = noteId,
                            drawingData = drawingData,
                            mathWidgets = mathWidgets,
                            pageLayout = pageLayout,
                            pageIndices = pageSelectionResult.getOrNull()?.pageIndices ?: emptyList(),
                            canvasConfig = canvasConfig,
                            pageContents = pageContents,
                            imageObjects = imageObjects,
                            noteContentFileStore = noteContentFileStore,
                            colorMode = state.colorMode,
                            mathRenderConfig = mathRenderConfig,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfExportForm(
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
    state: PdfExportScreenState,
    pageCount: Int,
    pageSelectionResult: PdfPageSelectionResult?,
    pageSelectionError: String?,
    dpiError: String?,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            stringResource(R.string.canvas_pdf_pages),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        OutlinedTextField(
            value = state.pageSelectionInput,
            onValueChange = { state.pageSelectionInput = it },
            label = { Text(stringResource(R.string.canvas_pdf_page_range)) },
            supportingText = {
                Text(pageSelectionError ?: stringResource(R.string.canvas_pdf_page_range_examples))
            },
            isError = pageSelectionError != null,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = pageSelectionResult?.let {
                stringResource(
                    R.string.canvas_pdf_selected_pages,
                    it.pageIndices.size,
                    pageCount,
                    it.normalizedText,
                )
            } ?: stringResource(R.string.canvas_pdf_document_pages, pageCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider()
        Text(
            stringResource(R.string.canvas_pdf_file),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        OutlinedTextField(
            value = state.fileNameInput,
            onValueChange = { state.fileNameInput = it },
            label = { Text(stringResource(R.string.canvas_pdf_file_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()
        Text(
            stringResource(R.string.canvas_pdf_quality),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        PdfExportDpiPreset.entries.forEach { preset ->
            PdfExportRadioRow(
                label = stringResource(R.string.canvas_pdf_dpi_value, preset.dpi),
                selected = !state.customDpiEnabled && state.selectedDpiPreset == preset,
                onSelect = {
                    state.customDpiEnabled = false
                    state.selectedDpiPreset = preset
                },
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = state.customDpiEnabled,
                    role = Role.Checkbox,
                    onValueChange = { state.customDpiEnabled = it },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = state.customDpiEnabled, onCheckedChange = null)
            Text(stringResource(R.string.canvas_pdf_custom_dpi))
        }
        if (state.customDpiEnabled) {
            OutlinedTextField(
                value = state.customDpiInput,
                onValueChange = { value -> state.customDpiInput = value.filter { it.isDigit() }.take(4) },
                label = { Text(stringResource(R.string.canvas_pdf_dpi)) },
                supportingText = {
                    Text(dpiError ?: stringResource(R.string.canvas_pdf_dpi_range, MIN_CUSTOM_DPI, MAX_CUSTOM_DPI))
                },
                isError = dpiError != null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        HorizontalDivider()
        Text(
            stringResource(R.string.canvas_pdf_color),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PdfExportRadioRow(
                label = stringResource(R.string.canvas_pdf_color),
                selected = state.colorMode == PdfExportColorMode.COLOR,
                onSelect = { state.colorMode = PdfExportColorMode.COLOR },
            )
            PdfExportRadioRow(
                label = stringResource(R.string.canvas_pdf_grayscale),
                selected = state.colorMode == PdfExportColorMode.GRAYSCALE,
                onSelect = { state.colorMode = PdfExportColorMode.GRAYSCALE },
            )
        }
    }
}

/** The whole row, label included, is the touch target; the RadioButton only shows the state. */
@Composable
private fun PdfExportRadioRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label)
    }
}

@Composable
private fun PdfExportPreviewList(
    modifier: Modifier,
    noteId: Long,
    drawingData: DrawingData,
    mathWidgets: List<com.lavacrafter.notes.math.MathWidget>,
    pageLayout: PageLayout,
    pageIndices: List<Int>,
    canvasConfig: CanvasConfig,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    noteContentFileStore: NoteContentFileStore?,
    colorMode: PdfExportColorMode,
    mathRenderConfig: MathRenderConfig,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxHeight()
            .background(Color(0xFF5F6368)),
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(vertical = 28.dp, horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        item {
            Text(
                stringResource(R.string.canvas_pdf_preview),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        items(items = pageIndices, key = { pageIndex -> pageIndex }) { pageIndex ->
            pageLayout.pageSpec(pageIndex)?.let { pageSpec ->
                PdfExportPreviewPage(
                    noteId = noteId,
                    drawingData = drawingData,
                    mathWidgets = mathWidgets,
                    pageLayout = pageLayout,
                    pageSpec = pageSpec,
                    canvasConfig = canvasConfig,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    noteContentFileStore = noteContentFileStore,
                    colorMode = colorMode,
                    mathRenderConfig = mathRenderConfig,
                )
            }
        }
    }
}

@Composable
private fun PdfExportPreviewPage(
    noteId: Long,
    drawingData: DrawingData,
    mathWidgets: List<com.lavacrafter.notes.math.MathWidget>,
    pageLayout: PageLayout,
    pageSpec: PageSpec,
    canvasConfig: CanvasConfig,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    noteContentFileStore: NoteContentFileStore?,
    colorMode: PdfExportColorMode,
    mathRenderConfig: MathRenderConfig,
    labelColor: Color = Color.White,
) {
    val context = LocalContext.current
    val previewWidthPx = with(LocalDensity.current) { 310.dp.roundToPx().coerceAtLeast(1) }
    val bitmapState by produceState<Bitmap?>(
        initialValue = null,
        previewWidthPx,
        pageSpec.index,
        drawingData.contentRevision,
        mathWidgets.hashCode(),
        pageContents.hashCode(),
        imageObjects.hashCode(),
        colorMode,
        mathRenderConfig,
    ) {
        val producerJob = currentCoroutineContext()[Job]
        val allocatedBitmap = AtomicReference<Bitmap?>()
        try {
            val renderedBitmap = withContext(Dispatchers.Default) {
                val targetWidth = previewWidthPx
                val outputScale = targetWidth / pageSpec.widthPx.coerceAtLeast(1f)
                val targetHeight = (pageSpec.heightPx * outputScale).roundToInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                allocatedBitmap.set(bitmap)
                val canvas = Canvas(bitmap)
                val handlesByPath = LinkedHashMap<String, PdfiumDocumentHandle>()
                try {
                    NotePdfPagePainter(context.applicationContext).drawPage(
                        canvas = canvas,
                        noteId = noteId,
                        drawingData = drawingData,
                        mathWidgets = mathWidgets,
                        pageLayout = pageLayout,
                        pageSpec = pageSpec,
                        canvasConfig = canvasConfig,
                        pageContents = pageContents,
                        imageObjects = imageObjects,
                        noteContentFileStore = noteContentFileStore,
                        handlesByPath = handlesByPath,
                        outputScale = outputScale,
                        colorMode = colorMode,
                        mathRenderConfig = mathRenderConfig,
                        isCanceled = { producerJob?.isActive == false },
                    )
                } finally {
                    handlesByPath.values.forEach { handle -> runCatching { handle.close() } }
                }
                bitmap
            }
            currentCoroutineContext().ensureActive()
            value = renderedBitmap
            allocatedBitmap.compareAndSet(renderedBitmap, null)
        } finally {
            allocatedBitmap.getAndSet(null)?.let { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }
    // Capture the bitmap this effect was keyed on. Reading the delegated state inside onDispose would see the
    // new value, so replacing null with a bitmap recycled the bitmap that was just about to be drawn.
    val shownBitmap = bitmapState
    DisposableEffect(shownBitmap) {
        onDispose {
            shownBitmap?.let { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(R.string.canvas_page_label, pageSpec.index + 1),
            color = labelColor,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        ElevatedCard(
            colors = CardDefaults.elevatedCardColors(containerColor = Color.White),
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 10.dp),
            shape = RoundedCornerShape(2.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(310.dp)
                    .height(310.dp * (pageSpec.heightPx / pageSpec.widthPx))
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFBDBDBD), RoundedCornerShape(2.dp)),
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = bitmapState
                if (bitmap == null) {
                    CircularProgressIndicator()
                } else {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(
                            R.string.canvas_pdf_page_preview_description,
                            pageSpec.index + 1,
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
