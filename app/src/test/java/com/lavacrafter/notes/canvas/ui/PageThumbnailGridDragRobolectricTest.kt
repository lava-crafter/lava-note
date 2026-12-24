// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where a dragged page goes when the cells are not all of one height. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w500dp-h800dp-mdpi")
class PageThumbnailGridDragRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val moves = mutableListOf<Pair<Long, Int>>()
    private val places = mutableListOf<Int>()
    private var count by mutableStateOf(0)

    @Test
    fun aPageStaysPutWhenOnlyTheRowsUnderTheFingerChange() {
        // Two wide pages, then two tall ones: with a tall page in it, the first row reaches down to the finger.
        show(width = 260.dp, heights = listOf(80, 80, 160, 160))
        val start = center(1)
        val end = Offset(center(4).x, 130f)
        drag(start) { moveTo(end) }
        places.clear()
        repeat(7) { step -> move { moveTo(end + Offset(0f, if (step % 2 == 0) 2f else 0f)) } }
        assertEquals("the page does not jump to and fro", setOf(3), places.toSet() + 3)
        release()
        assertEquals(listOf(1L to 3), moves)
    }

    @Test
    fun theLowerPartOfAPageInTheLastRowIsNotTheEnd() {
        // Three columns; the last row has two pages and a footer that is shorter than they are.
        show(width = 380.dp, heights = List(5) { 160 })
        val lowerPart = bounds(4).let { Offset(it.center.x, it.bottom - 6f) }
        drag(center(1)) { moveTo(lowerPart) }
        release()
        assertEquals(listOf(1L to 3), moves)
    }

    @Test
    fun belowThePagesAndOverTheFooterIsTheEnd() {
        show(width = 380.dp, heights = List(5) { 160 })
        drag(center(1)) { moveTo(compose.onNodeWithTag("footer").fetchSemanticsNode().boundsInRoot.center) }
        release()
        assertEquals(listOf(1L to 4), moves)
    }

    @Test
    fun aPageHeldAboveTheGridFollowsItToTheTop() {
        show(width = 260.dp, heights = List(60) { 126 })
        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("page:41"))
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("pages-list").performTouchInput {
            down(bounds(41).center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            moveBy(Offset(0f, 30f))
            moveTo(Offset(center.x / 2, -80f))
        }
        // In small steps, as the pages are only laid out in between.
        repeat(60) {
            compose.mainClock.advanceTimeBy(100)
            compose.onNodeWithTag("pages-list").fetchSemanticsNode()
        }
        compose.onNodeWithTag("pages-list").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(41L, moves.single().first)
        assertTrue("${moves.single()}", moves.single().second <= 1)
    }

    /** The new page takes the cell of the footer, which goes on to a row of its own. */
    @Test
    fun theFooterStaysInSightAfterAddingAPageWithIt() {
        show(width = 260.dp, heights = List(20) { 160 }, count = 19)
        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("footer"))
        compose.waitForIdle()
        compose.runOnIdle { count = 20 }
        compose.waitForIdle()
        compose.onNodeWithTag("footer").assertIsDisplayed()
        // Not when it was out of sight.
        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("page:1"))
        compose.runOnIdle { count = 19 }
        compose.waitForIdle()
        compose.runOnIdle { count = 20 }
        compose.waitForIdle()
        compose.onNodeWithTag("page:1").assertIsDisplayed()
    }

    private fun show(width: Dp, heights: List<Int>, count: Int = heights.size) {
        this.count = count
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(width).height(700.dp)) {
                    PageThumbnailGrid(
                        pageIds = (1L..this@PageThumbnailGridDragRobolectricTest.count).toList(), currentPageId = 1,
                        onMovePage = { id, index -> moves += id to index; false },
                        header = {},
                        footer = { Box(Modifier.fillMaxWidth().height(100.dp).testTag("footer")) },
                    ) { id, index, _ ->
                        if (id == 1L) places += index
                        Box(Modifier.fillMaxWidth().height(heights[id.toInt() - 1].dp).testTag("page:$id"))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun bounds(id: Long) = compose.onNodeWithTag("page:$id").fetchSemanticsNode().boundsInRoot
    private fun center(id: Long) = bounds(id).center

    private fun drag(start: Offset, then: TouchInjectionScope.() -> Unit) {
        move {
            down(start)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            moveBy(Offset(0f, 30f))
        }
        move(then)
    }

    private fun move(block: TouchInjectionScope.() -> Unit) {
        compose.onNodeWithTag("pages-list").performTouchInput(block)
        compose.waitForIdle()
    }

    private fun release() = move { up() }
}
