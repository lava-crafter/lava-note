// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.RectF
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lavacrafter.notes.canvas.ui.CanvasRouteMetrics
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 9B record §19 (C2): the route content reads the viewport only through derived states and
 * [CanvasRouteFrameScope], so a pan recomposes the scopes that need every frame and not the route content.
 * The shape below is the one CanvasScreen uses: route content, three slots, frame scopes with effects keyed by
 * per-frame values, and callbacks that read delegates when they run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasRouteFrameScopeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class Viewport {
        val originX = mutableDoubleStateOf(0.0)
        val originY = mutableDoubleStateOf(0.0)
    }

    private class Counts {
        var route = 0
        var surface = 0
        var chrome = 0
        var frameScope = 0
        val effectRuns = mutableListOf<Float>()
        var callback: (() -> RectF)? = null
    }

    @Composable
    private fun C2Shape(viewport: Viewport, counts: Counts) {
        CanvasRoute(modifier = Modifier.fillMaxSize()) {
            SideEffect { counts.route++ }
            val maxWidth = 1000f
            val maxHeight = 1000f
            val viewportRectState = remember(viewport, maxWidth, maxHeight) {
                derivedStateOf {
                    CanvasRouteMetrics.viewportRect(maxWidth, maxHeight, viewport.originX.doubleValue, viewport.originY.doubleValue, 1f)
                }
            }
            val viewportRect by viewportRectState
            val currentPageIndex by remember(viewportRectState) {
                derivedStateOf { (viewportRectState.value.centerY() / PAGE_HEIGHT).toInt() }
            }
            counts.callback = { viewportRect }
            CanvasRouteFrameScope {
                SideEffect { counts.frameScope++ }
                LaunchedEffect(viewportRect.top) { counts.effectRuns += viewportRect.top }
            }
            CanvasRouteSlots(
                surfaceLayer = {
                    SideEffect { counts.surface++ }
                    viewportRect.top
                },
                overlayLayer = {},
                chromeLayer = {
                    SideEffect { counts.chrome++ }
                    currentPageIndex
                },
            )
        }
    }

    /** The shape before C2: the route content reads the viewport while composing. */
    @Composable
    private fun BeforeC2Shape(viewport: Viewport, counts: Counts) {
        CanvasRoute(modifier = Modifier.fillMaxSize()) {
            SideEffect { counts.route++ }
            val viewportRect = CanvasRouteMetrics.viewportRect(1000f, 1000f, viewport.originX.doubleValue, viewport.originY.doubleValue, 1f)
            LaunchedEffect(viewportRect.top) { counts.effectRuns += viewportRect.top }
        }
    }

    private fun pan(viewport: Viewport, steps: Int, dy: Double) {
        repeat(steps) {
            composeRule.runOnIdle { viewport.originY.doubleValue += dy }
            composeRule.waitForIdle()
        }
    }

    @Test
    fun panWithinAPageRecomposesFrameScopesAndSurfaceButNotTheRouteContent() {
        val viewport = Viewport()
        val counts = Counts()
        composeRule.setContent { C2Shape(viewport, counts) }
        composeRule.waitForIdle()
        val routeAfterFirst = counts.route
        val chromeAfterFirst = counts.chrome

        pan(viewport, steps = 20, dy = 10.0)

        composeRule.runOnIdle {
            assertEquals("route content", routeAfterFirst, counts.route)
            assertEquals("chrome reads only the page index", chromeAfterFirst, counts.chrome)
            assertEquals("frame scope once per frame", 21, counts.frameScope)
            assertEquals("surface once per frame", 21, counts.surface)
            assertEquals("effect restarts once per frame, in order", (0..20).map { it * 10f }, counts.effectRuns)
            assertEquals("callbacks read the current value", 200f, counts.callback!!.invoke().top)
        }
    }

    @Test
    fun crossingAPageRecomposesTheRouteContentOnlyWhenThePageIndexChanges() {
        val viewport = Viewport()
        val counts = Counts()
        composeRule.setContent { C2Shape(viewport, counts) }
        composeRule.waitForIdle()
        val chromeAfterFirst = counts.chrome

        // Centre moves from 500 to 2500: page index 0 -> 1 at 1500 and 1 -> 2 at 2500.
        pan(viewport, steps = 20, dy = 100.0)

        composeRule.runOnIdle {
            assertEquals("chrome recomposes on the two page changes", chromeAfterFirst + 2, counts.chrome)
            assertEquals(21, counts.frameScope)
        }
    }

    @Test
    fun beforeC2TheRouteContentRecomposesOnEveryFrame() {
        val viewport = Viewport()
        val counts = Counts()
        composeRule.setContent { BeforeC2Shape(viewport, counts) }
        composeRule.waitForIdle()

        pan(viewport, steps = 20, dy = 10.0)

        composeRule.runOnIdle {
            assertEquals(21, counts.route)
            assertEquals((0..20).map { it * 10f }, counts.effectRuns)
        }
    }

    private companion object {
        const val PAGE_HEIGHT = 1000f
    }
}
