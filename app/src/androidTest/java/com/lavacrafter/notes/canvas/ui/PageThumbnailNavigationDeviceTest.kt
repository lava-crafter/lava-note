// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PageThumbnailNavigationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @org.junit.Before fun prepareOrientation() = com.lavacrafter.notes.prepareUiPhase2Orientation()
    @org.junit.After fun verifyOrientation() = com.lavacrafter.notes.assertUiPhase2Orientation()
    private val ids = (1001L..1200L).toList()
    @Test fun actualThumbnailsHighlightCurrentPageAndUseVisibleAreaRule() {
        val pages = ids.mapIndexed { index, id -> com.lavacrafter.notes.data.PageContentData(pageId = id, pageIndex = index) }
        val layout = com.lavacrafter.notes.model.PageLayout.build(pages, 794f, 1123f, 20f)
        val spec = layout.pageSpecById(1100)!!
        val transform = com.lavacrafter.notes.model.CanvasViewportTransform(1f, 0f, -spec.topPx + 50f)
        assertEquals(1100L, currentVisiblePage(layout, transform, 1f, 800f, 700f)?.pageId)
        val gapTransform = com.lavacrafter.notes.model.CanvasViewportTransform(1f, 0f, -spec.bottomPx + 30f)
        assertEquals(1101L, currentVisiblePage(layout, gapTransform, 1f, 800f, 700f)?.pageId)
        var selected: Int? = null
        compose.setContent {
            androidx.compose.material3.MaterialTheme {
                androidx.compose.material3.Surface(Modifier.width(280.dp).height(450.dp)) {
                    PageThumbnailList(PageThumbnailSource(noteId = 1, branchId = "main", pageLayout = layout, pageContents = pages,
                        loadedPageIds = ids.toSet(), drawingData = com.lavacrafter.notes.data.DrawingData(), imageObjects = emptyList(),
                        mathWidgets = emptyList(), mathRenderConfig = com.lavacrafter.notes.math.MathRenderConfig.Default,
                        canvasConfig = com.lavacrafter.notes.model.CanvasConfig(), noteContentFileStore = null, reader = null),
                        1100, { selected = it }, com.lavacrafter.notes.data.NotePageDefaults(), false,
                        { _, _ -> }, { _, _ -> }, {}, { _, _ -> false }, {})
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("page-thumbnail:1100").assertIsDisplayed().assertIsSelected().performClick()
        assertEquals(99, selected)
        val directory = java.io.File(compose.activity.getExternalFilesDir(null), "ui-phase2").apply { mkdirs() }
        androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation())
            .takeScreenshot(java.io.File(directory, "pages-current-middle.png"))
    }
    private fun centered(id: Long) {
        val list = compose.onNodeWithTag("pages-list").fetchSemanticsNode().boundsInRoot
        val item = compose.onNodeWithTag("test-page:$id").fetchSemanticsNode().boundsInRoot
        assertTrue("page $id center=${item.center.y} viewport=${list.center.y}", kotlin.math.abs(item.center.y - list.center.y) < 5f)
    }
    @Test fun middlePageCentersWithHeaderAndMixedHeightsAndDoesNotFollowClicks() {
        val current = mutableStateOf<Long?>(1100)
        var opened: Long? = null
        compose.setContent {
            PageThumbnailGrid(ids, current.value, Modifier.width(280.dp).height(360.dp), header = { Text("Settings", Modifier.height(73.dp)) }) { id, _, _ ->
                Text("Page $id", Modifier.fillMaxWidth().height(if (id % 2L == 0L) 140.dp else 210.dp).testTag("test-page:$id").clickable { opened = id; current.value = id })
            }
        }
        compose.waitForIdle()
        centered(1100)
        val progress = compose.onNodeWithTag("pages-scrollbar").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        compose.onNodeWithTag("pages-scrollbar").performSemanticsAction(SemanticsActions.SetProgress) { it(progress) }
        compose.waitForIdle()
        centered(1100)
        compose.onNodeWithTag("pages-list").performScrollToIndex(150)
        compose.onNodeWithTag("test-page:1150").performClick()
        assertEquals(1150L, opened)
        compose.onNodeWithTag("test-page:1100").assertDoesNotExist()
    }
    @Test fun reopenCentersLatestPageAndReorderLeavesTheGridWhereItIs() {
        val shown = mutableStateOf(true)
        val current = mutableStateOf<Long?>(1100)
        val order = mutableStateOf(ids)
        compose.setContent {
            if (shown.value) PageThumbnailGrid(order.value, current.value, Modifier.width(280.dp).height(360.dp), header = { Text("Settings") }) { id, _, _ ->
                Text("Page $id", Modifier.fillMaxWidth().height(140.dp).testTag("test-page:$id"))
            }
        }
        compose.waitForIdle(); centered(1100)
        compose.runOnIdle { order.value = ids.filter { it != 1100L }.toMutableList().apply { add(170, 1100L) } }
        compose.waitForIdle()
        // Its cell can still be there below the edge, where its way out of sight ended.
        assertFalse(compose.onNodeWithTag("test-page:1100").isDisplayed())
        compose.onNodeWithTag("test-page:1101").assertIsDisplayed()
        compose.runOnIdle { shown.value = false; current.value = 1050 }
        compose.runOnIdle { shown.value = true }
        compose.waitForIdle(); centered(1050)
    }
    @Test fun edgePagesClampAndScrollbarTapDragDoNotOpenCanvasPages() {
        var opened = 0
        compose.setContent {
            PageThumbnailGrid(ids, 1001L, Modifier.width(280.dp).height(360.dp), header = { Text("Settings", Modifier.testTag("settings")) }) { id, _, _ ->
                Text("Page $id", Modifier.fillMaxWidth().height(140.dp).testTag("test-page:$id").clickable { opened++ })
            }
        }
        compose.onNodeWithTag("test-page:1001").assertIsDisplayed()
        compose.onNodeWithTag("settings").assertIsDisplayed()
        compose.onNodeWithTag("pages-scrollbar").performTouchInput { click(Offset(center.x, height - 2f)) }
        compose.waitForIdle()
        compose.onNodeWithTag("test-page:1200").assertIsDisplayed()
        compose.onNodeWithTag("pages-scrollbar").performTouchInput { swipe(Offset(center.x, height - 2f), Offset(center.x, 2f), 600) }
        compose.waitForIdle()
        compose.onNodeWithTag("test-page:1001").assertIsDisplayed()
        assertEquals(0, opened)
    }
    @Test fun lastPageOpensAtEndAndShortListsHaveNoScrollbar() {
        val order = mutableStateOf(ids)
        val current = mutableStateOf<Long?>(1200L)
        compose.setContent {
            PageThumbnailGrid(order.value, current.value, Modifier.width(280.dp).height(360.dp), header = { Text("Settings") }) { id, _, _ ->
                Text("Page $id", Modifier.fillMaxWidth().height(140.dp).testTag("test-page:$id"))
            }
        }
        compose.onNodeWithTag("test-page:1200").assertIsDisplayed()
        compose.onNodeWithTag("pages-scrollbar").assertIsDisplayed()
        compose.runOnIdle { order.value = listOf(1200) }
        compose.onNodeWithTag("pages-scrollbar").assertDoesNotExist()
    }
}
