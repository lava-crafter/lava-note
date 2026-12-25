// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The page grid of the sidebar: its cells, the long press, and dragging a page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class PageThumbnailListRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var ids by mutableStateOf((1L..5L).toList())
    private var inFlight by mutableStateOf(false)
    private var current by mutableStateOf<Long?>(1L)
    private val moves = mutableListOf<Pair<Long, Int>>()
    private val opened = mutableListOf<Int>()
    private val inserted = mutableListOf<Long>()

    @Test
    fun pagesStandSideBySideAndTheLastCellAddsOne() {
        show(height = 700)
        val first = bounds("page-thumbnail:1")
        val second = bounds("page-thumbnail:2")
        assertEquals(first.top, second.top)
        assertTrue(second.left >= first.right)
        compose.onNodeWithTag("page-thumbnail:1").assertIsSelected()
        compose.onNodeWithTag("page-thumbnail:2").performClick()
        assertEquals(listOf(1), opened)

        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("pages-action-add-page"))
        compose.onNodeWithTag("pages-action-add-page").performClick()
        assertEquals("after the last page", listOf(5L), inserted)
    }

    @Test
    fun aLongPressInPlaceOpensTheMenuAndNothingElse() {
        show(height = 700)
        compose.onNodeWithTag("page-thumbnail:2").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("lava-menu-item:duplicate").assertIsDisplayed()
        assertEquals(emptyList<Int>(), opened)
        assertEquals(emptyList<Pair<Long, Int>>(), moves)
    }

    @Test
    fun aPageCanBeDroppedFirstLastAndInBetween() {
        show(height = 700)
        drag(from = 4, to = 1)
        drag(from = 1, to = 2)
        drag(from = 2, to = 5)
        assertEquals(listOf(4L to 0, 1L to 2, 2L to 4), moves)
        compose.onAllNodesWithTag("lava-menu-item:duplicate").assertCountEquals(0)
        assertEquals("a drag is no tap", emptyList<Int>(), opened)
    }

    @Test
    fun aPageDroppedWhereItWasDoesNotMove() {
        show(height = 700)
        val grid = bounds("pages-list")
        val start = bounds("page-thumbnail:1").center - grid.topLeft
        compose.onNodeWithTag("pages-list").performTouchInput {
            down(start)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(-30f, 0f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<Pair<Long, Int>>(), moves)
        compose.onAllNodesWithTag("pages-dragged").assertCountEquals(0)
    }

    /** Pages that are out of sight have no part in where the page lands. */
    @Test
    fun aDragAfterScrollingAwayAndBackLandsOnThePageUnderTheFinger() {
        ids = (1L..9L).toList()
        show(height = 330)
        listOf(5, 9, 3).forEach { scrollTo(it.toLong()) }
        scrollTo(1)
        drag(from = 1, to = 2)
        assertEquals(listOf(1L to 1), moves)
    }

    @Test
    fun holdingAPageAtTheEdgeScrollsPastWhereItsOwnCellWas() {
        ids = (1L..60L).toList()
        show(height = 500)
        val grid = bounds("pages-list")
        val start = bounds("page-thumbnail:1").center - grid.topLeft
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("pages-list").performTouchInput {
            down(start)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            moveBy(Offset(0f, 40f))
            moveTo(Offset(start.x, height - 2f))
        }
        compose.mainClock.advanceTimeBy(6_000)
        compose.onAllNodesWithTag("pages-dragged", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithTag("pages-list").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(1L, moves.single().first)
        assertTrue("${moves.single()}", moves.single().second > 20)
    }

    @Test
    fun aDragEndsWithoutAMoveWhenThePagesChangeMeanwhile() {
        show(height = 700)
        val grid = bounds("pages-list")
        val start = bounds("page-thumbnail:1").center - grid.topLeft
        val target = bounds("page-thumbnail:4").center - grid.topLeft
        compose.onNodeWithTag("pages-list").performTouchInput {
            down(start)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            moveTo(target)
        }
        compose.runOnIdle { ids = listOf(1, 2, 4, 5) }
        compose.waitForIdle()
        compose.onNodeWithTag("pages-list").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(emptyList<Pair<Long, Int>>(), moves)
    }

    @Test
    fun aMoveThatFailsPutsThePageBack() {
        show(height = 700, applyMoves = false)
        val place = bounds("page-thumbnail:1")
        drag(from = 1, to = 4)
        assertEquals(listOf(1L to 3), moves)
        assertTrue("it stays where it was dropped", bounds("page-thumbnail:1").top > place.top)
        compose.runOnIdle { inFlight = false }
        compose.waitForIdle()
        assertEquals(place, bounds("page-thumbnail:1"))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun theMenuAndMovingWorkWithoutTouch() {
        show(height = 700)
        compose.onNodeWithTag("page-thumbnail:2").requestFocus()
        compose.onNodeWithTag("page-thumbnail:2").performKeyInput { pressKey(Key.Menu) }
        compose.waitForIdle()
        compose.onNodeWithTag("lava-menu-item:insert-after").performClick()
        assertEquals(listOf(2L), inserted)

        compose.onNodeWithTag("page-thumbnail:3").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        compose.onNodeWithTag("lava-menu-item:duplicate").assertIsDisplayed()

        fun moveActions(id: Long) = compose.onNodeWithTag("page-thumbnail:$id").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Move later"), moveActions(1).map { it.label })
        assertEquals(listOf("Move earlier"), moveActions(5).map { it.label })
        compose.runOnIdle { moveActions(3).single { it.label == "Move earlier" }.action() }
        assertEquals(listOf(3L to 1), moves)
    }

    private fun show(height: Int, applyMoves: Boolean = true) {
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(320.dp).height(height.dp)) {
                    val pages = ids.mapIndexed { index, id -> PageContentData(pageId = id, pageIndex = index, pageSize = PageSizeData(100f, 141f)) }
                    PageThumbnailList(
                        source = PageThumbnailSource(
                            noteId = 1, branchId = "main", pageLayout = PageLayout.build(pages, 100f, 141f, 0f), pageContents = pages,
                            loadedPageIds = emptySet(), drawingData = DrawingData(), imageObjects = emptyList(), mathWidgets = emptyList(),
                            mathRenderConfig = MathRenderConfig.Default, canvasConfig = CanvasConfig(), noteContentFileStore = null, reader = null,
                        ),
                        currentPageId = current,
                        onPageSelected = { opened += it },
                        pageDefaults = NotePageDefaults(),
                        pageActionInFlight = inFlight,
                        onInsertPageAfter = { id, _ -> inserted += id },
                        onDuplicatePage = { _, _ -> },
                        onDeletePage = {},
                        onMovePage = { id, index ->
                            moves += id to index
                            if (applyMoves) ids = pageOrderWith(ids, id, index) else inFlight = true
                            true
                        },
                        onUpdatePageDefaults = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun drag(from: Long, to: Long) {
        val grid = bounds("pages-list")
        val start = bounds("page-thumbnail:$from").center - grid.topLeft
        val end = bounds("page-thumbnail:$to").center - grid.topLeft
        compose.onNodeWithTag("pages-list").performTouchInput {
            down(start)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            repeat(10) { step -> moveTo(start + (end - start) * ((step + 1) / 10f)); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
    }

    private fun scrollTo(id: Long) {
        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("page-thumbnail:$id"))
        compose.waitForIdle()
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
}
