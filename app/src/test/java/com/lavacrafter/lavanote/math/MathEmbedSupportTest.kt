package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MathEmbedSupportTest {

    @Test
    fun normalizeMathEmbedSelectionRect_sortsDraggedCorners() {
        val rect = normalizeMathEmbedSelectionRect(
            start = Offset(12f, 18f),
            end = Offset(-4f, -6f),
        )

        assertEquals(-4f, rect.left, 0.001f)
        assertEquals(-6f, rect.top, 0.001f)
        assertEquals(12f, rect.right, 0.001f)
        assertEquals(18f, rect.bottom, 0.001f)
    }

    @Test
    fun computeDefaultMathEmbedBounds_preservesAspectRatioAndClampsToPage() {
        val bounds = computeDefaultMathEmbedBounds(
            selectedRectInMathCoordinates = rect(-4f, -2f, 4f, 2f),
            notePageRect = rect(0f, 100f, 800f, 1100f),
            visibleDocumentRect = rect(50f, 200f, 650f, 900f),
            viewportCenterInDocument = Offset(760f, 1080f),
        )

        assertEquals(390f, bounds.right - bounds.left, 0.001f)
        assertEquals(195f, bounds.bottom - bounds.top, 0.001f)
        assertTrue(bounds.left >= 0f)
        assertTrue(bounds.top >= 100f)
        assertTrue(bounds.right <= 800f)
        assertTrue(bounds.bottom <= 1100f)
    }

    @Test
    fun syncEmbedWidgetsWithWorkspace_onlyReplacesEmbedGeometry() {
        val workspacePoint = GeoObject.Point(3f, 4f)
        val embed = MathWidget(
            id = 1L,
            geoObjects = listOf(GeoObject.Point(0f, 0f)),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )
        val noteWidget = MathWidget(
            id = 2L,
            geoObjects = listOf(GeoObject.Point(7f, 8f)),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
        )

        val synced = syncEmbedWidgetsWithWorkspace(
            widgets = listOf(embed, noteWidget),
            workspaceGeoObjects = listOf(workspacePoint),
        )

        assertNotSame(embed.geoObjects, synced[0].geoObjects)
        assertSame(workspacePoint, synced[0].geoObjects.single())
        assertSame(noteWidget.geoObjects.single(), synced[1].geoObjects.single())
    }

    @Test
    fun matchesCanvasNotePage_usesStoredPageOffsetForEmbeds() {
        val embed = MathWidget(
            pageIndex = notePageIndexToStoredMathPageIndex(2),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )
        val legacy = MathWidget(pageIndex = 2, storageRole = MathWidgetStorageRole.LEGACY)

        assertTrue(embed.matchesCanvasNotePage(2))
        assertTrue(legacy.matchesCanvasNotePage(2))
    }

    private fun rect(left: Float, top: Float, right: Float, bottom: Float): RectF {
        return RectF().apply {
            this.left = left
            this.top = top
            this.right = right
            this.bottom = bottom
        }
    }
}
