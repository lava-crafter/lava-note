// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.RectF
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.workspace.MathNavigationSnapshot
import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
import com.lavacrafter.notes.workspace.MathPaneDraftState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class MathPaperNavigationActions {
    var ready by mutableStateOf(false)
    var navigateAfterSave: ((() -> Unit) -> Unit)? = null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MathPageScreen(
    noteId: Long,
    workspaceId: Long,
    workspacePageId: Long,
    contentRepository: DocumentSource,
    pageStateStore: MathPageStateStore,
    appPreferences: AppPreferences,
    returnTarget: MathEmbedReturnTarget?,
    onConfirmEmbedSelection: (MathEmbedInsertPayload) -> Unit,
    onNavigateBack: () -> Unit,
    onPreviewPathUpdated: (NotePreviewGenerationResult) -> Unit,
    pageSessionProvider: ((Long, Long) -> MathWorkspaceEditorSession)? = null,
    viewportStateProvider: ((Long, Long) -> MathPaneViewportState)? = null,
    draftStateProvider: ((Long, Long) -> MathPaneDraftState)? = null,
    onPageSelected: (MathWorkspacePageData, MathEmbedReturnTarget?) -> Unit = { _, _ -> },
    focused: Boolean = true,
    manageWindowExperience: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    var pages by remember(noteId) { mutableStateOf<List<MathWorkspacePageData>>(emptyList()) }
    var selectedPageId by remember(noteId) { mutableStateOf(workspacePageId) }
    var navigation by remember(noteId) { mutableStateOf(MathNavigationSnapshot()) }
    var embedTarget by remember(noteId) { mutableStateOf(returnTarget) }
    var loaded by remember(noteId) { mutableStateOf(false) }
    var busy by remember(noteId) { mutableStateOf(false) }
    var failed by remember(noteId) { mutableStateOf(false) }
    var showOverview by remember(noteId) { mutableStateOf(false) }
    val sessions = remember(noteId) { mutableMapOf<Long, MathWorkspaceEditorSession>() }
    val viewports = remember(noteId) { mutableMapOf<Long, MathPaneViewportState>() }
    val drafts = remember(noteId) { mutableMapOf<Long, MathPaneDraftState>() }
    val saveMutex = remember(noteId) { Mutex() }
    val pageActions = remember(noteId, selectedPageId) { MathPaperNavigationActions() }
    val tabScrollState = rememberLazyListState()
    val decimalPlaces by appPreferences.mathDecimalPlaces.collectAsState(initial = DEFAULT_MATH_DECIMAL_PLACES)

    suspend fun loadPages(): List<MathWorkspacePageData> {
        val workspaces = contentRepository.loadMathWorkspaces(noteId)
        return workspaces.flatMap { contentRepository.loadMathWorkspacePages(noteId, it.workspaceId) }
            .ifEmpty { listOfNotNull(contentRepository.ensureDefaultMathWorkspacePage(noteId)) }
    }

    suspend fun recordViewport(viewport: MathPageViewportSnapshot) {
        saveMutex.withLock {
            navigation = navigation.copy(
                viewports = navigation.viewports + (viewport.pageId to viewport),
            )
        }
    }

    suspend fun selectPage(page: MathWorkspacePageData, keepEmbedEditing: Boolean = false) {
        saveMutex.withLock {
            pageStateStore.selectPage(noteId, page.workspacePageId)
            navigation = navigation.copy(lastPageId = page.workspacePageId)
            // The screen may have been left while the page store write was suspended.
            currentCoroutineContext().ensureActive()
            selectedPageId = page.workspacePageId
            embedTarget = if (keepEmbedEditing) embedTarget else embedTarget?.forMathPage(page.workspaceId, page.workspacePageId)
            onPageSelected(page, embedTarget)
        }
    }

    LaunchedEffect(noteId) {
        try {
            pages = loadPages()
            navigation = pageStateStore.loadNavigation(noteId)
            val requestedId = if (returnTarget?.editingEmbedId != null) workspacePageId
                else navigation.lastPageId ?: workspacePageId
            val page = pages.firstOrNull { it.workspacePageId == requestedId } ?: pages.firstOrNull()
            if (page != null) selectPage(page, keepEmbedEditing = returnTarget?.editingEmbedId != null)
            loaded = true
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e("MathPages", "Cannot load papers for note=$noteId", t)
            failed = true
        }
    }
    LaunchedEffect(selectedPageId, pages) {
        val index = pages.indexOfFirst { it.workspacePageId == selectedPageId }
        if (index >= 0) tabScrollState.animateScrollToItem(index)
    }

    fun navigate(action: suspend () -> Unit) {
        pageActions.navigateAfterSave?.invoke {
            scope.launch {
                busy = true
                failed = false
                try { action() }
                catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    Log.e("MathPages", "Cannot navigate papers for note=$noteId", t)
                    failed = true
                } finally { busy = false }
            }
        }
    }

    val currentPage = pages.firstOrNull { it.workspacePageId == selectedPageId }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (loaded && currentPage != null) key(noteId, currentPage.workspacePageId) {
                val pageId = currentPage.workspacePageId
                MathPaperEditor(
                    noteId = noteId,
                    workspaceId = currentPage.workspaceId,
                    workspacePageId = pageId,
                    contentRepository = contentRepository,
                    pageStateStore = pageStateStore,
                    appPreferences = appPreferences,
                    returnTarget = embedTarget,
                    onConfirmEmbedSelection = onConfirmEmbedSelection,
                    onNavigateBack = onNavigateBack,
                    onPreviewPathUpdated = onPreviewPathUpdated,
                    sharedSession = pageSessionProvider?.invoke(currentPage.workspaceId, pageId)
                        ?: sessions.getOrPut(pageId) { MathWorkspaceEditorSession() },
                    retainedViewportState = viewportStateProvider?.invoke(currentPage.workspaceId, pageId)
                        ?: viewports.getOrPut(pageId) { MathPaneViewportState() },
                    retainedMathDraftState = draftStateProvider?.invoke(currentPage.workspaceId, pageId)
                        ?: drafts.getOrPut(pageId) { MathPaneDraftState() },
                    focused = focused,
                    manageWindowExperience = manageWindowExperience,
                    initialViewport = navigation.viewports[pageId],
                    onViewportChanged = ::recordViewport,
                    navigationActions = pageActions,
                )
            } else if (!failed) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.math_load_failed))
                    TextButton(onClick = onNavigateBack) { Text(stringResource(R.string.math_back)) }
                }
            }
        }
        if (failed) Text(stringResource(R.string.math_save_failed), color = MaterialTheme.colorScheme.error)
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { navigate { showOverview = true } }, enabled = pageActions.ready && !busy) {
                    Icon(Icons.Default.GridView, contentDescription = null)
                    Text(stringResource(R.string.math_pages))
                }
                LazyRow(Modifier.weight(1f), state = tabScrollState, verticalAlignment = Alignment.CenterVertically) {
                    items(pages, key = { it.workspacePageId }) { page ->
                        val selected = page.workspacePageId == selectedPageId
                        TextButton(
                            onClick = { if (!selected) navigate { selectPage(page) } },
                            enabled = pageActions.ready && !busy,
                            modifier = Modifier.testTag("math_page_tab_${page.workspacePageId}")
                                .semantics { this.selected = selected }
                                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, MaterialTheme.shapes.small)
                                .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, MaterialTheme.shapes.small),
                            shape = MaterialTheme.shapes.small,
                        ) { Text(page.name ?: stringResource(R.string.math_page_number, pages.indexOf(page) + 1)) }
                    }
                    item {
                        TextButton(
                            onClick = { navigate {
                                val owner = pages.firstOrNull { it.workspaceId == DEFAULT_MATH_WORKSPACE_ID }
                                    ?: pages.first()
                                val page = checkNotNull(contentRepository.createMathWorkspacePage(noteId, owner.workspaceId))
                                pages = loadPages()
                                navigation = navigation.copy(viewports = navigation.viewports - page.workspacePageId)
                                selectPage(page)
                            } },
                            enabled = pageActions.ready && !busy,
                            modifier = Modifier.testTag("math_new_page"),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Text(stringResource(R.string.math_toolbar_new_page))
                        }
                    }
                }
            }
        }
    }
    if (showOverview) ModalBottomSheet(
        onDismissRequest = { showOverview = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Text(stringResource(R.string.math_pages), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp))
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).testTag("math_page_overview"),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(pages, key = { it.workspacePageId }) { page ->
                Card(
                    onClick = {
                        showOverview = false
                        if (page.workspacePageId != selectedPageId) navigate { selectPage(page) }
                    },
                    enabled = pageActions.ready && !busy,
                    modifier = Modifier.testTag("math_page_preview_${page.workspacePageId}")
                        .semantics { selected = page.workspacePageId == selectedPageId },
                    border = if (page.workspacePageId == selectedPageId) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    MathPaperPreview(
                        noteId, page, navigation.viewports[page.workspacePageId], contentRepository,
                        (pageSessionProvider?.invoke(page.workspaceId, page.workspacePageId)
                            ?: sessions[page.workspacePageId])?.takeIf { it.isLoaded }?.widgets?.toList(),
                        MathRenderConfig.fromDecimalPlaces(decimalPlaces),
                    )
                    Text(page.name ?: stringResource(R.string.math_page_number, pages.indexOf(page) + 1), Modifier.padding(12.dp))
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun MathPaperPreview(
    noteId: Long,
    page: MathWorkspacePageData,
    viewport: MathPageViewportSnapshot?,
    repository: DocumentSource,
    retainedWidgets: List<MathWidget>?,
    config: MathRenderConfig,
) {
    var widgets by remember(noteId, page.workspacePageId) { mutableStateOf(retainedWidgets ?: emptyList()) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(noteId, page.workspacePageId, retainedWidgets) {
        try {
            widgets = retainedWidgets ?: repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e("MathPages", "Cannot load preview for page=${page.workspacePageId}", t)
            failed = true
        }
    }
    var previewSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val liveScale = viewport?.let { it.scale * previewSize.width.coerceAtLeast(1) / it.width }
        ?: initialMathWorkspaceScale(previewSize.width.coerceAtLeast(1).toFloat(), previewSize.height.coerceAtLeast(1).toFloat())
    val liveTransform = CanvasViewportTransform(liveScale,
        (previewSize.width * .5 - (viewport?.centerX ?: 0.0) * liveScale).toFloat(),
        (previewSize.height * .5 + (viewport?.centerY ?: 0.0) * liveScale).toFloat(), invertYAxis = true)
    val corner1 = liveTransform.screenToDocument(Offset.Zero)
    val corner2 = liveTransform.screenToDocument(Offset(previewSize.width.toFloat(), previewSize.height.toFloat()))
    val liveRect = RectF(corner1.x, corner2.y, corner2.x, corner1.y)
    val functions = com.lavacrafter.notes.math.compute.rememberMathPreparedFunctions(widgets, liveRect, liveScale, previewSize.width > 0)
    val message = functions.message(androidx.compose.ui.platform.LocalContext.current)
    val context = androidx.compose.ui.platform.LocalContext.current
    val renderer = remember(config, context) { MathWidgetRenderer(config).apply { text = com.lavacrafter.notes.math.MathRenderText.of(context) } }
    if (failed) Text(stringResource(R.string.math_load_failed))
    Canvas(Modifier.fillMaxWidth().aspectRatio(viewport?.let { it.width / it.height } ?: 1.4f)
        .onSizeChanged { previewSize = it }.background(Color(0xFFF5F2EA)).testTag("math_page_preview_image_${page.workspacePageId}")) {
        renderer.preparedFunctions = functions.functions
        renderer.functionsStale = functions.stale
        renderer.functionStatusText = message
        val previewScale = viewport?.let { it.scale * size.width / it.width }
            ?: initialMathWorkspaceScale(size.width, size.height)
        val transform = CanvasViewportTransform(
            previewScale,
            (size.width * 0.5 - (viewport?.centerX ?: 0.0) * previewScale).toFloat(),
            (size.height * 0.5 + (viewport?.centerY ?: 0.0) * previewScale).toFloat(),
            invertYAxis = true,
        )
        drawMathWorkspaceGrid(transform, size.width, size.height, 0f, settings = page.coordinates)
        val topLeft = transform.screenToDocument(Offset.Zero)
        val bottomRight = transform.screenToDocument(Offset(size.width, size.height))
        val rect = RectF(topLeft.x, bottomRight.y, bottomRight.x, topLeft.y)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val checkpoint = native.save()
            native.clipRect(0f, 0f, size.width, size.height)
            native.concat(transform.documentToScreenMatrix())
            widgets.forEach { native.drawMathWidget(it, rect, previewScale, renderer, showWidgetChrome = false) }
            native.restoreToCount(checkpoint)
        }
    }
}
