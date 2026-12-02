// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import android.graphics.Matrix
import android.graphics.RectF
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.CanvasElementSelection
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasMathSelectionTransformTest {
    @Test
    fun sourceWorkspaceActionRequiresExactlyOneSelectedEmbed() {
        val embed = MathWidget(
            id = 7L,
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )

        assertEquals(7L, singleSelectedMathEmbedId(CanvasElementSelection(mathWidgetIds = setOf(7L)), listOf(embed)))
        assertEquals(
            null,
            singleSelectedMathEmbedId(
                CanvasElementSelection(strokeIds = setOf(1), mathWidgetIds = setOf(7L)),
                listOf(embed),
            ),
        )
        assertEquals(null, singleSelectedMathEmbedId(CanvasElementSelection(mathWidgetIds = setOf(8L)), listOf(embed)))
    }

    @Test
    fun mixedSelectionMoveUpdatesMathEmbedBoundsAndTargetPageOwnershipTogether() {
        val layout = PageLayout(
            pageSpecs = listOf(
                PageSpec(0, 10L, 0f, 1_000f, 800f, 1_000f, PageContentData(pageIndex = 0)),
                PageSpec(1, 11L, 1_100f, 2_100f, 800f, 1_000f, PageContentData(pageIndex = 1)),
            ),
            pageGapPx = 100f,
        )
        val widget = MathWidget(
            id = 7L,
            bounds = RectF(100f, 100f, 300f, 250f),
            pageIndex = 1,
            notePageId = 10L,
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )

        val moved = transformMathWidgetForCanvasSelection(
            source = widget,
            startBounds = SelectionBounds(100f, 100f, 300f, 250f),
            transform = SelectionTransform(translationY = 1_100f),
            pageLayout = layout,
        )

        assertEquals(1_200f, moved.bounds.top, 0.001f)
        assertEquals(1_350f, moved.bounds.bottom, 0.001f)
        assertEquals(2, moved.pageIndex)
        assertEquals(11L, moved.notePageId)
    }

    @Test
    fun unifiedSelectionScaleResizesMathEmbedBounds() {
        val widget = MathWidget(
            id = 7L,
            bounds = RectF(100f, 100f, 300f, 250f),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )

        val scaled = transformMathWidgetForCanvasSelection(
            source = widget,
            startBounds = SelectionBounds(100f, 100f, 300f, 250f),
            transform = SelectionTransform(scaleX = 1.5f, scaleY = 0.5f),
            pageLayout = null,
        )

        assertEquals(50f, scaled.bounds.left, 0.001f)
        assertEquals(62.5f, scaled.bounds.top, 0.001f)
        assertEquals(350f, scaled.bounds.right, 0.001f)
        assertEquals(287.5f, scaled.bounds.bottom, 0.001f)
    }

    @Test
    fun rotationKeepsMathEmbedFrameAndStoresItsAngleSeparately() {
        val widget = MathWidget(
            id = 7L,
            bounds = RectF(100f, 100f, 300f, 250f),
            transform = Matrix(),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )

        val rotated = transformMathWidgetForCanvasSelection(
            source = widget,
            startBounds = SelectionBounds(100f, 100f, 300f, 250f),
            transform = SelectionTransform(rotationDegrees = 90f),
            pageLayout = null,
        )

        assertEquals(widget.bounds, rotated.bounds)
        assertEquals(90f, rotated.rotationDegrees, 0.001f)
        assertSame(widget.transform, rotated.transform)
        assertEquals(150f, rotated.documentBounds().width(), 0.001f)
        assertEquals(200f, rotated.documentBounds().height(), 0.001f)

        val viewport = rotated.contentViewportOrDefault()
        val topCenter = floatArrayOf(viewport.centerX(), viewport.bottom)
        rotated.contentToDocumentMatrix().mapPoints(topCenter)
        assertEquals(rotated.documentBounds().right, topCenter[0], 0.001f)
        assertEquals(rotated.bounds.centerY(), topCenter[1], 0.001f)
    }

    @Test
    fun scaleAfterRotationKeepsMathEmbedAspectRatioAndAngle() {
        val widget = MathWidget(
            id = 7L,
            bounds = RectF(100f, 100f, 300f, 250f),
            rotationDegrees = 90f,
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )

        val scaled = transformMathWidgetForCanvasSelection(
            source = widget,
            startBounds = SelectionBounds(100f, 100f, 300f, 250f),
            transform = SelectionTransform(
                translationY = 50f,
                scaleX = 1.5f,
                scaleY = 1f,
            ),
            pageLayout = null,
        )

        assertEquals(300f, scaled.bounds.width(), 0.001f)
        assertEquals(225f, scaled.bounds.height(), 0.001f)
        assertEquals(widget.bounds.width() / widget.bounds.height(), scaled.bounds.width() / scaled.bounds.height(), 0.001f)
        assertEquals(90f, scaled.rotationDegrees, 0.001f)
        assertEquals(225f, scaled.bounds.centerY(), 0.001f)
    }
}
