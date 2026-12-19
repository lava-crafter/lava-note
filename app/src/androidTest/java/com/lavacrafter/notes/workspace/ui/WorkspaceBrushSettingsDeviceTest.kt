// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.test.assertContentDescriptionContains
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.BrushSettingsSnapshot
import com.lavacrafter.notes.data.MathPageStateStore
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceRepository
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import com.lavacrafter.notes.canvas.ui.openPenPage

@OptIn(ExperimentalSerializationApi::class)
class WorkspaceBrushSettingsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var container: AppContainer
    private lateinit var original: BrushSettingsSnapshot
    private lateinit var database: AppDatabase
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var workspace: WorkspaceViewModel
    private lateinit var library: WorkspaceLibraryViewModel
    private var paneA = ROOT_PANE_ID
    private var paneB = ROOT_PANE_ID
    private val viewModels = ViewModelStore()
    private val visible = mutableStateOf(true)
    private val noteIds = mutableListOf<Long>()

    @Before
    fun prepare() {
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).wakeUp()
        val context = compose.activity.applicationContext
        compose.runOnUiThread {
            compose.activity.setShowWhenLocked(true)
            compose.activity.setTurnScreenOn(true)
            compose.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        container = AppContainer(context)
        original = runBlocking { container.appPreferences.loadBrushSettings() }
        runBlocking { container.appPreferences.setBrushSettings(container.canvasBrushController.state.snapshot()) }
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        fileStore = NoteContentFileStore(context)
        val metadata = PageMetadataStore(fileStore, ProtoBuf)
        val firstId = System.currentTimeMillis()
        repeat(3) { index ->
            val id = firstId + index
            runBlocking { database.noteDao().insertNote(NoteEntity(id = id, title = "Brush pane $index", folderId = null)) }
            metadata.initializeNote(id, NotePageDefaults())
            noteIds.add(id)
        }
        val repository = WorkspaceRepository(database.workspaceDao())
        workspace = WorkspaceViewModel(database.noteDao(), container.appPreferences, repository,
            MathPageStateStore(container.noteContentRepository, repository))
        library = WorkspaceLibraryViewModel(
            LibraryRepository(
                database.noteDao(), fileStore, container.appPreferences,
                database, TaskTargetLifecycle(database),
            ),
        )
        viewModels.put("workspace", workspace)
        viewModels.put("library", library)
        runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            workspace.openStandaloneNote(noteIds[0])
            paneA = workspace.state.value.focusedPaneId
            paneB = checkNotNull(workspace.splitPaneWithNote(paneA, SplitDirection.Right, noteIds[1]))
        } }
    }

    @After
    fun restore() {
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        runBlocking {
            container.appPreferences.loadBrushSettings()
            container.appPreferences.setBrushSettings(original)
        }
        compose.runOnUiThread { viewModels.clear() }
        database.close()
        noteIds.forEach(fileStore::deleteNoteFiles)
    }

    @Test
    fun closingOldPaneKeepsSavedNameAndOtherPaneShowsTheSameName() {
        showWorkspace()
        openPenSettings()
        compose.onNodeWithTag("pen-preset-name").performTextReplacement("草稿")
        compose.waitUntil(5_000) { savedName() == "草稿" }
        compose.onNodeWithTag("panel-page-back").performClick()
        compose.runOnIdle { workspace.focusPane(paneA) }
        openPenPanel()
        compose.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen1.value}").assertContentDescriptionContains("草稿")
        compose.runOnIdle { closePaneA() }
        waitForCanvasCount(1)
        assertEquals("草稿", runBlocking { container.appPreferences.loadBrushSettings() }.penPresets[0].name)
        compose.runOnIdle { workspace.focusPane(paneB) }
        openPenPanel()
        compose.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen1.value}").assertContentDescriptionContains("草稿")
    }

    @Test
    fun closingOldPaneAndWorkspaceImmediatelyKeepsThePendingChange() {
        showWorkspace()
        openPenSettings()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("pen-preset-name").performTextReplacement("速记")
        compose.runOnIdle {
            container.canvasBrushController.saveDebounced(container.canvasBrushController.state.snapshot())
            closePaneA()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { visible.value = false }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("workspace-root").assertDoesNotExist()
        assertEquals("速记", runBlocking { container.appPreferences.loadBrushSettings() }.penPresets[0].name)
    }

    @Test
    fun openingAnotherCanvasDoesNotReloadOldPreferencesOverLiveSettings() {
        showWorkspace()
        openPenSettings()
        compose.onNodeWithTag("panel-page-back").performClick()
        compose.runOnIdle {
            val pen = container.canvasBrushController.state.penPresets[0]
            pen.rename("新分屏")
            container.canvasBrushController.state.markPenEdited(pen.id)
        }
        runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            checkNotNull(workspace.splitPaneWithNote(paneB, SplitDirection.Bottom, noteIds[2]))
        } }
        waitForCanvasCount(3)
        openPenPanel()
        compose.onNodeWithTag("pen-preset-${BrushPresetId.DefaultPen1.value}").assertContentDescriptionContains("新分屏")
        assertEquals("新分屏", container.canvasBrushController.state.penPresets[0].name)
    }

    private fun showWorkspace() {
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize().testTag("workspace-test-host")) {
                    if (visible.value) WorkspaceRoute(
                        workspaceViewModel = workspace,
                        strokeManager = container.strokeManager,
                        contentRepository = container.noteContentRepository,
                        appPreferences = container.appPreferences,
                        brushController = container.canvasBrushController,
                        noteDao = database.noteDao(),
                        onPreviewPathUpdated = { _, _ -> },
                        onWorkspaceEmpty = { visible.value = false },
                        libraryViewModel = library,
                        pendingPlacementNoteIds = emptySet(),
                        onPlaceExternalNote = { _, _ -> },
                        onDismissExternalNote = {},
                        windowClass = LavaWindowClass.Compact,
                    )
                }
            }
        }
        waitForCanvasCount(2)
        compose.waitUntil(5_000) { container.canvasBrushController.isLoaded }
    }

    private fun waitForCanvasCount(count: Int) {
        compose.waitUntil(30_000) {
            val panes = workspace.state.value.panes.keys
            panes.size == count && panes.all { pane ->
                compose.onAllNodes(
                    hasTestTag(AutomationTags.canvasSurface) and
                        hasAnyAncestor(hasTestTag(AutomationTags.workspacePane(pane.value))),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isNotEmpty()
            }
        }
        compose.waitForIdle()
    }

    private fun openPenPanel() {
        if (compose.onAllNodesWithTag("pen-preset-options").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag(AutomationTags.canvasActionPen).performClick()
        }
        compose.onNodeWithTag("pen-preset-options").assertExists()
    }

    private fun openPenSettings() {
        openPenPanel()
        compose.openPenPage(BrushPresetId.DefaultPen1)
        compose.onNodeWithTag("pen-preset-name").assertExists()
    }

    private fun closePaneA() {
        val state = workspace.state.value
        val tab = checkNotNull(state.panes.getValue(paneA).activeTabId)
        workspace.close(WorkspaceTabRef(state.workspaceId, paneA, tab, state.tabs.getValue(tab).noteId))
    }

    private fun savedName() = runBlocking { container.appPreferences.brushSettings.first().penPresets.firstOrNull()?.name }
}
