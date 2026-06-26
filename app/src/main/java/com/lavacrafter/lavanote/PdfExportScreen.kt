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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val MIN_CUSTOM_DPI = 72
private const val MAX_CUSTOM_DPI = 1200

@Stable
class PdfExportScreenState(defaultFileName: String) {
    var pageSelectionInput by mutableStateOf("all")
    var fileNameInput by mutableStateOf(defaultFileName)
    var selectedDpiPreset by mutableStateOf(PdfExportDpiPreset.DPI_300)
    var customDpiEnabled by mutableStateOf(false)
    var customDpiInput by mutableStateOf(PdfExportDpiPreset.DPI_300.dpi.toString())
    var colorMode by mutableStateOf(PdfExportColorMode.COLOR)

    fun resolvedFileName(): String {
        val trimmed = fileNameInput.trim().ifBlank { "note.pdf" }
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
    exporting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String, NotePdfExportOptions) -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val state = remember(defaultFileName) { PdfExportScreenState(defaultFileName) }
    val pageSelectionResult = parsePdfPageSelection(state.pageSelectionInput, pageLayout.pageCount)
    val pageSelectionError = pageSelectionResult.exceptionOrNull()?.message
    val dpi = state.resolvedDpi()
    val dpiError = if (dpi == null) "Custom DPI must be $MIN_CUSTOM_DPI-$MAX_CUSTOM_DPI." else null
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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text(
                    text = "Export PDF",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss, enabled = !exporting) {
                    Text("Cancel")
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
                        Text("Export")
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
                            PdfExportForm(
                                state = state,
                                pageCount = pageLayout.pageCount,
                                pageSelectionResult = pageSelectionResult.getOrNull(),
                                pageSelectionError = pageSelectionError,
                                dpiError = dpiError,
                            )
                        }
                        item {
                            Text("Preview", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        items(pageSelectionResult.getOrNull()?.pageIndices ?: emptyList()) { pageIndex ->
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
    state: PdfExportScreenState,
    pageCount: Int,
    pageSelectionResult: PdfPageSelectionResult?,
    pageSelectionError: String?,
    dpiError: String?,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Pages", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = state.pageSelectionInput,
            onValueChange = { state.pageSelectionInput = it },
            label = { Text("Page range") },
            supportingText = {
                Text(pageSelectionError ?: "Examples: all, only odds, only even, 1-3, 1,2,3")
            },
            isError = pageSelectionError != null,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = pageSelectionResult?.let { "Selected ${it.pageIndices.size} of $pageCount pages: ${it.normalizedText}" }
                ?: "Document has $pageCount pages.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider()
        Text("File", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = state.fileNameInput,
            onValueChange = { state.fileNameInput = it },
            label = { Text("File name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()
        Text("Quality", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        PdfExportDpiPreset.entries.forEach { preset ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = !state.customDpiEnabled && state.selectedDpiPreset == preset,
                    onClick = {
                        state.customDpiEnabled = false
                        state.selectedDpiPreset = preset
                    },
                )
                Text("${preset.dpi} DPI")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = state.customDpiEnabled,
                onCheckedChange = { state.customDpiEnabled = it },
            )
            Text("Custom DPI")
        }
        if (state.customDpiEnabled) {
            OutlinedTextField(
                value = state.customDpiInput,
                onValueChange = { value -> state.customDpiInput = value.filter { it.isDigit() }.take(4) },
                label = { Text("DPI") },
                supportingText = { Text(dpiError ?: "$MIN_CUSTOM_DPI-$MAX_CUSTOM_DPI") },
                isError = dpiError != null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        HorizontalDivider()
        Text("Color", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = state.colorMode == PdfExportColorMode.COLOR,
                onClick = { state.colorMode = PdfExportColorMode.COLOR },
            )
            Text("Color")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = state.colorMode == PdfExportColorMode.GRAYSCALE,
                onClick = { state.colorMode = PdfExportColorMode.GRAYSCALE },
            )
            Text("Grayscale")
        }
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
                "Preview",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        items(pageIndices) { pageIndex ->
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
    labelColor: Color = Color.White,
) {
    val context = LocalContext.current
    val bitmapState by produceState<Bitmap?>(
        initialValue = null,
        pageSpec.index,
        drawingData.contentRevision,
        mathWidgets.hashCode(),
        pageContents.hashCode(),
        imageObjects.hashCode(),
        colorMode,
    ) {
        value = withContext(Dispatchers.Default) {
            val targetWidth = 620
            val outputScale = targetWidth / pageSpec.widthPx.coerceAtLeast(1f)
            val targetHeight = (pageSpec.heightPx * outputScale).roundToInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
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
                )
            } finally {
                handlesByPath.values.forEach { handle -> runCatching { handle.close() } }
            }
            bitmap
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            "Page ${pageSpec.index + 1}",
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
                        contentDescription = "Page ${pageSpec.index + 1} preview",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
