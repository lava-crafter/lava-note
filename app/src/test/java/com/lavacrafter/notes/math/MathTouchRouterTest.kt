// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathTouchRouterTest {
    @Test
    fun firstNewCanvasCanEnterBeforeLoadAndInteractAfterEmptyLoadCompletes() {
        var loaded = false
        val widgets = mutableListOf<MathWidget>()
        var tappedId: Long? = null
        val router = lifecycleRouter(
            widgetsProvider = { widgets },
            readyProvider = { loaded },
            onTapped = { tappedId = it },
        )

        assertFalse(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        loaded = true
        assertFalse(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        widgets += testWidget(101L)
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_UP, 25f, 20f)))
        assertEquals(101L, tappedId)
    }

    @Test
    fun workspacePageSwitchCancelsPageAAndRoutesToPageBStableId() {
        var loaded = true
        var widgets = listOf(testWidget(201L))
        val tappedIds = mutableListOf<Long>()
        val router = lifecycleRouter(
            widgetsProvider = { widgets },
            readyProvider = { loaded },
            onTapped = tappedIds::add,
        )

        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        loaded = false
        router.cancelInteraction()
        widgets = listOf(testWidget(202L))
        loaded = true
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_UP, 25f, 20f)))

        assertEquals(listOf(202L), tappedIds)
    }

    @Test
    fun loadingDoesNotConsumeTapHoverOrPickTargets() {
        val router = lifecycleRouter(
            widgetsProvider = { listOf(testWidget(301L)) },
            readyProvider = { false },
        )

        assertFalse(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertFalse(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_HOVER_MOVE, 25f, 20f)))
        assertNull(router.pickTargetAt(Offset(25f, 20f)))
        assertNull(router.pickPointTargetAt(Offset(25f, 20f)))
    }

    @Test
    fun replacingEntireWidgetListSelectsTheNewStableId() {
        var widgets = listOf(testWidget(401L))
        val tappedIds = mutableListOf<Long>()
        val router = lifecycleRouter(widgetsProvider = { widgets }, onTapped = tappedIds::add)

        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_UP, 25f, 20f)))
        widgets = listOf(testWidget(402L))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_UP, 25f, 20f)))

        assertEquals(listOf(401L, 402L), tappedIds)
    }

    @Test
    fun presentationRecompositionKeepsRouterOperational() {
        var displayScale = 1f
        var widgets = listOf(testWidget(501L))
        val tappedIds = mutableListOf<Long>()
        val router = MathTouchRouter(
            widgetsProvider = { widgets },
            updateWidget = { _, _ -> },
            screenToDocument = { x, y -> Offset(x, y) },
            displayScaleProvider = { displayScale },
            onWidgetTapped = { id, _ -> tappedIds += id },
        )

        displayScale = 1.25f
        widgets = widgets.map { it.copy(label = "localized/theme recomposition") }
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_UP, 25f, 20f)))
        assertEquals(listOf(501L), tappedIds)
    }
    @Test
    fun canvasEmbedUsesPreciseFrameHandlesSoBodyDragMovesWithoutResizing() {
        val widgets = mutableListOf(
            MathWidget(
                id = 7L,
                bounds = RectF(0f, 0f, 100f, 80f),
                interactionMode = MathWidgetInteractionMode.EMBED,
                storageRole = MathWidgetStorageRole.EMBED,
            ),
        )
        val router = MathTouchRouter(
            widgetsProvider = { widgets },
            updateWidget = { index, update -> widgets[index] = update(widgets[index]) },
            screenToDocument = { x, y -> Offset(x, y) },
            hitRadiusPx = 40f,
            frameHandleRadiusPx = 12f,
        )

        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_MOVE, 35f, 30f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_UP, 35f, 30f)))

        val moved = widgets.single().bounds
        assertEquals(10f, moved.left, 0.001f)
        assertEquals(10f, moved.top, 0.001f)
        assertEquals(110f, moved.right, 0.001f)
        assertEquals(90f, moved.bottom, 0.001f)
    }

    @Test
    fun canvasEmbedCornerDragResizesWithPreciseHandle() {
        val widgets = mutableListOf(
            MathWidget(
                id = 8L,
                bounds = RectF(0f, 0f, 100f, 80f),
                interactionMode = MathWidgetInteractionMode.EMBED,
                storageRole = MathWidgetStorageRole.EMBED,
            ),
        )
        val router = MathTouchRouter(
            widgetsProvider = { widgets },
            updateWidget = { index, update -> widgets[index] = update(widgets[index]) },
            screenToDocument = { x, y -> Offset(x, y) },
            hitRadiusPx = 40f,
            frameHandleRadiusPx = 12f,
        )

        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 5f, 5f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_MOVE, -20f, -16f)))
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_UP, -20f, -16f)))

        val resized = widgets.single().bounds
        assertTrue(resized.width() > 100f)
        assertTrue(resized.height() > 80f)
        assertEquals(100f, resized.right, 0.001f)
        assertEquals(80f, resized.bottom, 0.001f)
    }

    @Test
    fun cancelInteractionClearsFocusedStableWidgetIdBeforePageReplacement() {
        var widgets = listOf(
            MathWidget(
                id = 101L,
                bounds = RectF(0f, 0f, 100f, 80f),
                interactionMode = MathWidgetInteractionMode.EMBED,
                storageRole = MathWidgetStorageRole.EMBED,
            ),
        )
        var focusedWidgetId: Long? = null
        val router = MathTouchRouter(
            widgetsProvider = { widgets },
            updateWidget = { _, _ -> },
            screenToDocument = { x, y -> Offset(x, y) },
            frameHandleRadiusPx = 12f,
            onFocusedWidgetChanged = { focusedWidgetId = it },
        )

        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertEquals(101L, focusedWidgetId)
        router.cancelInteraction()
        widgets = listOf(widgets.single().copy(id = 202L))

        assertNull(focusedWidgetId)
        assertTrue(router.onTouchEvent(fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f)))
        assertEquals(202L, focusedWidgetId)
    }

    private fun fingerEvent(action: Int, x: Float, y: Float): MotionEvent {
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 0.1f
        }
        return MotionEvent.obtain(
            0L,
            16L,
            action,
            1,
            arrayOf(properties),
            arrayOf(coordinates),
            0,
            0,
            1f,
            1f,
            0,
            0,
            android.view.InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
    }

    private fun testWidget(id: Long) = MathWidget(
        id = id,
        bounds = RectF(0f, 0f, 100f, 80f),
        interactionMode = MathWidgetInteractionMode.EMBED,
        storageRole = MathWidgetStorageRole.EMBED,
    )

    private fun lifecycleRouter(
        widgetsProvider: () -> List<MathWidget>,
        readyProvider: () -> Boolean = { true },
        onTapped: (Long) -> Unit = {},
    ) = MathTouchRouter(
        widgetsProvider = widgetsProvider,
        updateWidget = { _, _ -> },
        screenToDocument = { x, y -> Offset(x, y) },
        frameHandleRadiusPx = 12f,
        interactionReadyProvider = readyProvider,
        onWidgetTapped = { id, _ -> onTapped(id) },
    )
}
