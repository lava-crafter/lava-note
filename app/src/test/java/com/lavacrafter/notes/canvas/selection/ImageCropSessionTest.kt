// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import org.junit.Assert.*
import org.junit.Test

class ImageCropSessionTest {
    private val image = ImageObjectData(1L, 0, 10L, "images/a.png", 100f, 200f, 400f, 200f, 400, 200)

    @Test fun eachEdgeChangesOnlyItsOwnCoordinate() {
        val cases = listOf(
            Triple(Offset(100f, 300f), Offset(200f, 320f), ImageCropRect(left = 0.25f)),
            Triple(Offset(500f, 300f), Offset(400f, 320f), ImageCropRect(right = 0.75f)),
            Triple(Offset(300f, 200f), Offset(320f, 250f), ImageCropRect(top = 0.25f)),
            Triple(Offset(300f, 400f), Offset(320f, 350f), ImageCropRect(bottom = 0.75f)),
        )
        cases.forEach { (start, end, expected) ->
            val session = ImageCropSession().apply { begin(image) }
            session.beginDrag(start, 4f)
            session.updateDrag(end)
            assertEquals(expected, session.draft!!.crop)
            assertEquals(image, session.draft!!.before)
        }
    }

    @Test fun smallImageEdgeMidpointIsNotCapturedByOverlappingCornerTargets() {
        val session = ImageCropSession().apply { begin(image.copy(width = 80f, height = 50f, intrinsicWidth = 80, intrinsicHeight = 50)) }
        assertEquals(SelectionHandle.LEFT_CENTER, session.beginDrag(Offset(100f, 225f), 32f))
        session.updateDrag(Offset(120f, 225.2f))
        assertEquals(ImageCropRect(left = 0.25f), session.draft!!.crop)
    }

    @Test fun smallImageInteriorRemainsMovableWhenResizeTargetsOverlap() {
        val small = image.copy(width = 80f, height = 50f, intrinsicWidth = 80, intrinsicHeight = 50)
        val session = ImageCropSession().apply { begin(small.withCrop(ImageCropRect(0.1f, 0.1f, 0.9f, 0.9f))) }
        assertEquals(SelectionHandle.MOVE, session.beginDrag(Offset(140f, 225f), 32f))
        session.updateDrag(Offset(144f, 227f))
        assertEquals(0.8f, session.draft!!.crop.width, 0.00001f)
        assertEquals(0.8f, session.draft!!.crop.height, 0.00001f)
        assertEquals(0.15f, session.draft!!.crop.left, 0.00001f)
    }

    @Test fun allCornersAreFreeAndWinOverEdges() {
        val corners = listOf(
            Triple(Offset(100f, 200f), Offset(140f, 260f), ImageCropRect(left = 0.1f, top = 0.3f)),
            Triple(Offset(500f, 200f), Offset(460f, 260f), ImageCropRect(top = 0.3f, right = 0.9f)),
            Triple(Offset(500f, 400f), Offset(460f, 340f), ImageCropRect(right = 0.9f, bottom = 0.7f)),
            Triple(Offset(100f, 400f), Offset(140f, 340f), ImageCropRect(left = 0.1f, bottom = 0.7f)),
        )
        corners.forEach { (start, end, expected) ->
            val session = ImageCropSession().apply { begin(image) }
            assertTrue(session.beginDrag(start, 10f) in listOf(SelectionHandle.TOP_LEFT, SelectionHandle.TOP_RIGHT, SelectionHandle.BOTTOM_RIGHT, SelectionHandle.BOTTOM_LEFT))
            session.updateDrag(end)
            assertEquals(expected.left, session.draft!!.crop.left, 0.00001f)
            assertEquals(expected.top, session.draft!!.crop.top, 0.00001f)
            assertEquals(expected.right, session.draft!!.crop.right, 0.00001f)
            assertEquals(expected.bottom, session.draft!!.crop.bottom, 0.00001f)
        }
    }

    @Test fun edgesCannotCrossAndKeepOneSourcePixel() {
        val session = ImageCropSession().apply { begin(image) }
        session.beginDrag(Offset(100f, 300f), 5f)
        session.updateDrag(Offset(10_000f, 300f))
        assertEquals(1f / 400f, session.draft!!.crop.width, 0.000001f)
        session.updateDrag(Offset(-10_000f, 300f))
        assertEquals(ImageCropRect(), session.draft!!.crop)
    }

    @Test fun insideMovesWindowWithoutResizingAndClampsToSource() {
        val session = ImageCropSession().apply { begin(image.withCrop(ImageCropRect(0.25f, 0.25f, 0.75f, 0.75f))) }
        assertEquals(SelectionHandle.MOVE, session.beginDrag(Offset(300f, 300f), 5f))
        session.updateDrag(Offset(2_000f, -2_000f))
        assertEquals(ImageCropRect(0.5f, 0f, 1f, 0.5f), session.draft!!.crop)
    }

    @Test fun rotatedCropPreservesWorldPositionAndRestoresFullImage() {
        val original = image.copy(rotationDegrees = 90f)
        val cropped = original.withCrop(ImageCropRect(left = 0.5f))
        assertEquals(200f, cropped.xOnPage, 0.001f)
        assertEquals(300f, cropped.yOnPage, 0.001f)
        assertEquals(200f, cropped.width, 0.001f)
        assertEquals(200f, cropped.height, 0.001f)
        assertEquals(original, cropped.withCrop(ImageCropRect()))
        val session = ImageCropSession().apply { begin(original) }
        assertEquals(SelectionHandle.LEFT_CENTER, session.beginDrag(Offset(300f, 100f), 5f))
        session.updateDrag(Offset(300f, 300f))
        assertEquals(ImageCropRect(left = 0.5f), session.draft!!.crop)
    }

    @Test fun repeatedCropAndRestoreRespectLaterMoveScaleAndRotation() {
        val cropped = image.withCrop(ImageCropRect(0.25f, 0.2f, 0.75f, 0.8f))
            .copy(xOnPage = 80f, yOnPage = 90f, width = 600f, height = 60f, rotationDegrees = 37f)
        val restored = cropped.withCrop(ImageCropRect())
        val again = restored.withCrop(cropped.crop)
        assertEquals(cropped.xOnPage, again.xOnPage, 0.001f)
        assertEquals(cropped.yOnPage, again.yOnPage, 0.001f)
        assertEquals(cropped.width, again.width, 0.001f)
        assertEquals(cropped.height, again.height, 0.001f)
        assertEquals(37f, again.rotationDegrees)
    }

    @Test fun cancelCurrentDragRetainsEarlierDraftAndCancelSessionDoesNotChangeOriginal() {
        val session = ImageCropSession().apply { begin(image) }
        session.beginDrag(Offset(100f, 300f), 5f)
        session.updateDrag(Offset(200f, 300f))
        session.endDrag()
        session.beginDrag(Offset(300f, 400f), 5f)
        session.updateDrag(Offset(300f, 350f))
        session.endDrag(cancel = true)
        assertEquals(ImageCropRect(left = 0.25f), session.draft!!.crop)
        session.cancel()
        assertNull(session.draft)
        assertEquals(ImageCropRect(), image.crop)
    }

    @Test fun outsideDoesNotStartDragAndUnchangedFinishReturnsOriginal() {
        val session = ImageCropSession().apply { begin(image) }
        assertEquals(SelectionHandle.NONE, session.beginDrag(Offset(20f, 20f), 5f))
        session.updateDrag(Offset(200f, 250f))
        assertSame(image, session.finish()!!.result)
        assertNull(session.draft)
    }
}
