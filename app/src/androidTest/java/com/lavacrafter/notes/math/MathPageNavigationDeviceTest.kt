// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MathPageScreen
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MathPageNavigationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun keepTestWindowVisible() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                compose.activity.setShowWhenLocked(true)
                compose.activity.setTurnScreenOn(true)
            } else {
                compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
            }
            compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    @Test
    fun newPaperCanBeEditedAndSwitchedThroughPreview() {
        val repository = NoteContentRepository(context, StrokeManager())
        val noteId = System.currentTimeMillis()
        val first = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }
        val store = MathPageStateStore(repository, WorkspaceRepository(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().workspaceDao()))
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                MathPageScreen(noteId, first.workspaceId, first.workspacePageId, repository, store, AppPreferences(context),
                    null, {}, {}, {}, manageWindowExperience = false)
            }
        }
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("math_new_page").fetchSemanticsNodes().isNotEmpty() &&
                compose.onNodeWithTag("math_new_page").fetchSemanticsNode().config
                    .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Disabled) == null
        }
        compose.onNodeWithTag("math_new_page").performClick()
        compose.waitUntil(20_000) { runBlocking { repository.loadMathWorkspacePages(noteId, 1).size == 2 } }
        val second = runBlocking { repository.loadMathWorkspacePages(noteId, 1).last() }
        compose.onNodeWithTag("math_page_tab_${second.workspacePageId}").assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.math_toolbar_point)).performClick()
        compose.onNodeWithText(context.getString(R.string.math_x)).performTextReplacement("1")
        compose.onNodeWithText(context.getString(R.string.math_y)).performTextReplacement("2")
        compose.waitUntil(20_000) { compose.mathAddReady() }
        compose.onNodeWithText(context.getString(R.string.math_add_to_page)).performScrollTo()
        compose.onNodeWithText(context.getString(R.string.math_add_to_page)).performClick()
        compose.waitUntil(20_000) { runBlocking {
            repository.loadMathWorkspaceWidgets(noteId, 1, second.workspacePageId).isNotEmpty()
        } }
        assertTrue(runBlocking { repository.loadMathWorkspaceWidgets(noteId, 1, first.workspacePageId).isEmpty() })
        compose.onNodeWithText(context.getString(R.string.math_pages)).performClick()
        compose.onNodeWithTag("math_page_preview_${first.workspacePageId}").performClick()
        awaitSelectedTab(first.workspacePageId)
        compose.onNodeWithTag("math_page_tab_${second.workspacePageId}").performClick()
        awaitSelectedTab(second.workspacePageId)
        assertTrue(runBlocking { repository.loadMathWorkspaceWidgets(noteId, 1, second.workspacePageId).isNotEmpty() })
    }

    @Test
    fun closingAndReopeningRestoresPageAndViewportWhileEmbedOpenFocusesItsSource() {
        val repository = NoteContentRepository(context, StrokeManager())
        val noteId = System.currentTimeMillis()
        val first = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }
        val second = runBlocking { repository.createMathWorkspacePage(noteId, 1, "Second paper") }
        runBlocking {
            repository.saveMathWorkspaceContent(noteId, 1, second.workspacePageId, listOf(
                createMathPointWidgetAt(MathPoint(5.0, 7.0)).copy(
                    geoObjects = listOf(
                        GeoObject.Point(5.0, 7.0, color = android.graphics.Color.RED),
                        GeoObject.FunctionGraph("7", rawInput = "y=7", color = android.graphics.Color.BLUE),
                    ),
                    workspaceId = 1, workspacePageId = second.workspacePageId,
                    storageRole = MathWidgetStorageRole.WORKSPACE,
                ),
            ))
        }
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val savedGraph = runBlocking { repository.loadMathWorkspaceWidgets(noteId, 1, second.workspacePageId) }
            .flatMap { it.geoObjects }.filterIsInstance<GeoObject.FunctionGraph>().single()
        assertEquals("y=7", savedGraph.rawInput)
        assertEquals(android.graphics.Color.BLUE, savedGraph.color)
        val sessionRepository = WorkspaceRepository(database.workspaceDao())
        val store = MathPageStateStore(repository, sessionRepository)
        val saved = MathPageViewportSnapshot(second.workspacePageId, 64f, 5.0, 7.0, 800f, 600f)
        runBlocking { sessionRepository.saveMathNavigation(noteId, MathNavigationSnapshot(second.workspacePageId, mapOf(second.workspacePageId to saved))) }
        var shown by mutableStateOf(true)
        var target by mutableStateOf<MathEmbedReturnTarget?>(null)
        var providers = mutableMapOf<Long, MathPaneViewportState>()
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                if (shown) MathPageScreen(
                    noteId, first.workspaceId, first.workspacePageId, repository, store, AppPreferences(context),
                    target, {}, {}, {},
                    viewportStateProvider = { _, id -> providers.getOrPut(id) { MathPaneViewportState() } },
                    manageWindowExperience = false,
                )
            }
        }
        compose.waitUntil(20_000) { providers[second.workspacePageId]?.scale == 64f }
        compose.onNodeWithTag("math_page_tab_${second.workspacePageId}").assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.math_pages)).performClick()
        compose.waitForIdle()
        val bounds = compose.onNodeWithTag("math_page_preview_image_${second.workspacePageId}", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInWindow
        compose.waitUntil(25_000) {
            val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return@waitUntil false
            try {
                (bounds.top.toInt().coerceAtLeast(0) until bounds.bottom.toInt().coerceAtMost(image.height)).any { y ->
                    (bounds.left.toInt().coerceAtLeast(0) until bounds.right.toInt().coerceAtMost(image.width)).any { x ->
                        image.getPixel(x, y).let { pixel -> android.graphics.Color.blue(pixel) > 190 &&
                            android.graphics.Color.red(pixel) < 77 && android.graphics.Color.green(pixel) < 77 }
                    }
                }
            } finally { image.recycle() }
        }
        val screenshot = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        var redPixels = 0
        for (y in bounds.top.toInt().coerceAtLeast(0) until bounds.bottom.toInt().coerceAtMost(screenshot.height)) {
            for (x in bounds.left.toInt().coerceAtLeast(0) until bounds.right.toInt().coerceAtMost(screenshot.width)) {
                val pixel = screenshot.getPixel(x, y)
                if (android.graphics.Color.red(pixel) > 190 && android.graphics.Color.green(pixel) < 77 && android.graphics.Color.blue(pixel) < 77) redPixels++
            }
        }
        File(context.getExternalFilesDir(null), "math-pages-preview.png").outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        assertTrue("Preview must contain the saved source point: bounds=$bounds screenshot=${screenshot.width}x${screenshot.height}", redPixels > 0)
        compose.onNodeWithTag("math_page_preview_${second.workspacePageId}").performClick()
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
        val restored = runBlocking { WorkspaceRepository(database.workspaceDao()).loadNoteLastSession(noteId)!!.mathNavigation }
        assertEquals(second.workspacePageId, restored.lastPageId)
        assertEquals(5.0, restored.viewports.getValue(second.workspacePageId).centerX, 0.001)
        assertEquals(7.0, restored.viewports.getValue(second.workspacePageId).centerY, 0.001)
        compose.runOnIdle {
            providers = mutableMapOf()
            shown = true
        }
        compose.waitUntil(20_000) { providers[second.workspacePageId]?.scale == 64f }
        compose.onNodeWithTag("math_page_tab_${second.workspacePageId}").assertIsSelected()
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
        compose.runOnIdle {
            providers = mutableMapOf()
            target = MathEmbedReturnTarget(noteId, workspacePageId = first.workspacePageId,
                viewportCenterDocumentX = 0f, viewportCenterDocumentY = 0f, editingEmbedId = 77,
                targetContentViewportLeft = 10f, targetContentViewportTop = 20f,
                targetContentViewportRight = 14f, targetContentViewportBottom = 24f)
            shown = true
        }
        compose.waitUntil(20_000) { providers[first.workspacePageId]?.scale?.let { it > 0 } == true }
        compose.onNodeWithTag("math_page_tab_${first.workspacePageId}").assertIsSelected()
        compose.waitForIdle()
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
        compose.waitUntil(20_000) { runBlocking {
            sessionRepository.loadNoteLastSession(noteId)?.mathNavigation?.viewports?.get(first.workspacePageId)
                ?.let { kotlin.math.abs(it.centerX - 12.0) < 0.001 && kotlin.math.abs(it.centerY - 22.0) < 0.001 } == true
        } }
    }

    // Page switches finish after the async save of the current page; tabs stay disabled until then.
    private fun awaitSelectedTab(pageId: Long) {
        val tag = "math_page_tab_$pageId"
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag(tag) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).assertIsSelected()
    }
}
