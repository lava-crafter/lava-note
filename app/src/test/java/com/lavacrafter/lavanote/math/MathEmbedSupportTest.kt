package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun workspaceDetection_doesNotTreatLegacyPageZeroAsWorkspace() {
        val legacyPageZero = MathWidget(pageIndex = 0, storageRole = MathWidgetStorageRole.LEGACY)
        val workspace = MathWidget(pageIndex = 0, storageRole = MathWidgetStorageRole.WORKSPACE)

        assertFalse(legacyPageZero.isWorkspaceWidgetForMathPage())
        assertTrue(workspace.isWorkspaceWidgetForMathPage())
        assertTrue(legacyPageZero.isRenderableOnMainNote())
        assertFalse(workspace.isRenderableOnMainNote())
    }

    @Test
    fun upsertMathEmbedWidget_addsNewEmbedFromLatestWorkspaceWidgets() {
        val workspacePoint = GeoObject.Point(3f, 4f)
        val workspaceWidget = MathWidget(
            id = 10L,
            geoObjects = listOf(workspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
        )
        val noteWidget = MathWidget(
            id = 11L,
            geoObjects = listOf(GeoObject.Point(7f, 8f)),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
        )
        val payload = embedPayload(editingEmbedId = null)

        val result = upsertMathEmbedWidget(
            widgets = listOf(workspaceWidget, noteWidget),
            payload = payload,
            notePageRect = rect(0f, 0f, 1000f, 1000f),
            visibleDocumentRect = rect(0f, 0f, 1000f, 1000f),
        )

        assertEquals(3, result.widgets.size)
        val embed = result.widgets.single { it.id == result.selectedWidgetId }
        assertEquals(MathWidgetStorageRole.EMBED, embed.storageRole)
        assertEquals(MathWidgetInteractionMode.EMBED, embed.interactionMode)
        assertEquals(notePageIndexToStoredMathPageIndex(1), embed.pageIndex)
        assertSame(workspacePoint, embed.geoObjects.single())
    }

    @Test
    fun upsertMathEmbedWidget_updatesExistingEmbedInsteadOfAddingDuplicate() {
        val workspacePoint = GeoObject.Point(9f, 10f)
        val workspaceWidget = MathWidget(
            id = 20L,
            geoObjects = listOf(workspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
        )
        val existingEmbedBounds = rect(10f, 20f, 210f, 220f)
        val existingEmbed = MathWidget(
            id = 21L,
            geoObjects = listOf(GeoObject.Point(0f, 0f)),
            bounds = existingEmbedBounds,
            contentViewport = rect(-1f, -1f, 1f, 1f),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
            pageIndex = notePageIndexToStoredMathPageIndex(1),
        )
        val payload = embedPayload(editingEmbedId = existingEmbed.id)

        val result = upsertMathEmbedWidget(
            widgets = listOf(workspaceWidget, existingEmbed),
            payload = payload,
            notePageRect = rect(0f, 0f, 1000f, 1000f),
            visibleDocumentRect = rect(0f, 0f, 1000f, 1000f),
        )

        assertEquals(2, result.widgets.size)
        assertEquals(existingEmbed.id, result.selectedWidgetId)
        val updatedEmbed = result.widgets.single { it.id == existingEmbed.id }
        assertSame(workspacePoint, updatedEmbed.geoObjects.single())
        assertEquals(-2f, updatedEmbed.contentViewport!!.left, 0.001f)
        assertEquals(3f, updatedEmbed.contentViewport!!.right, 0.001f)
        assertEquals(existingEmbedBounds.left, updatedEmbed.bounds.left, 0.001f)
        assertEquals(existingEmbedBounds.top, updatedEmbed.bounds.top, 0.001f)
    }


    @Test
    fun syncEmbedWidgetsWithWorkspaceWidgets_usesExplicitSourceIds() {
        val firstWorkspacePoint = GeoObject.Point(1f, 1f)
        val secondWorkspacePoint = GeoObject.Point(2f, 2f)
        val firstWorkspace = MathWidget(
            id = 31L,
            geoObjects = listOf(firstWorkspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
        )
        val secondWorkspace = MathWidget(
            id = 32L,
            geoObjects = listOf(secondWorkspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
        )
        val embed = MathWidget(
            id = 33L,
            geoObjects = listOf(GeoObject.Point(0f, 0f)),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
            embedSourceWorkspacePageIndex = 0,
            embedSourceWidgetIds = listOf(secondWorkspace.id),
        )

        val resolved = syncEmbedWidgetsWithWorkspaceWidgets(
            widgets = listOf(firstWorkspace, secondWorkspace, embed),
            workspaceWidgets = listOf(firstWorkspace, secondWorkspace),
        )

        val resolvedEmbed = resolved.single { it.id == embed.id }
        assertSame(secondWorkspacePoint, resolvedEmbed.geoObjects.single())
        assertFalse(resolvedEmbed.embedSourceMissing)
    }

    @Test
    fun resolveMathEmbedWidgets_marksExplicitEmbedMissingWhenWorkspaceIsGone() {
        val embed = MathWidget(
            id = 41L,
            geoObjects = listOf(GeoObject.Point(0f, 0f)),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
            embedSourceWorkspacePageIndex = 0,
            embedSourceWidgetIds = listOf(99L),
        )

        val resolved = resolveMathEmbedWidgets(listOf(embed)).single()

        assertTrue(resolved.embedSourceMissing)
        assertTrue(resolved.geoObjects.isEmpty())
    }

    @Test
    fun upsertMathEmbedWidget_recordsSourceMetadataForNewEmbed() {
        val workspaceWidget = MathWidget(
            id = 51L,
            geoObjects = listOf(GeoObject.Point(5f, 6f)),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )

        val result = upsertMathEmbedWidget(
            widgets = listOf(workspaceWidget),
            payload = embedPayload(editingEmbedId = null),
            notePageRect = rect(0f, 0f, 1000f, 1000f),
            visibleDocumentRect = rect(0f, 0f, 1000f, 1000f),
        )

        val embed = result.widgets.single { it.id == result.selectedWidgetId }
        assertEquals(0, embed.embedSourceWorkspacePageIndex)
        assertEquals(listOf(workspaceWidget.id), embed.embedSourceWidgetIds)
        assertFalse(embed.embedSourceMissing)
    }

    private fun embedPayload(editingEmbedId: Long?): MathEmbedInsertPayload {
        return MathEmbedInsertPayload(
            returnTarget = MathEmbedReturnTarget(
                noteId = 1L,
                notePageIndex = 1,
                viewportCenterDocumentX = 500f,
                viewportCenterDocumentY = 500f,
                editingEmbedId = editingEmbedId,
            ),
            selectedRectLeft = -2f,
            selectedRectTop = -3f,
            selectedRectRight = 3f,
            selectedRectBottom = 4f,
        )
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
