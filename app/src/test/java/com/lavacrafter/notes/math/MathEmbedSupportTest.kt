// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MathEmbedSupportTest {
    @Test
    fun switchingPapersKeepsNotePlacementAndExitsExistingEmbedEditing() {
        val target = MathEmbedReturnTarget(
            noteId = 9, branchId = "branch-b", notePageId = 81,
            workspaceId = 1, workspacePageId = 2, notePageIndex = 4,
            viewportCenterDocumentX = 3f, viewportCenterDocumentY = 7f,
            editingEmbedId = 55, targetContentViewportLeft = -1f,
            targetContentViewportTop = -2f, targetContentViewportRight = 1f, targetContentViewportBottom = 2f,
        )
        val changed = target.forMathPage(1, 3)
        assertEquals(3L, changed.workspacePageId)
        assertNull(changed.editingEmbedId)
        assertNull(changed.targetContentViewport())
        assertEquals(target.notePageId, changed.notePageId)
        assertEquals(target.branchId, changed.branchId)
        assertEquals(target.viewportCenterInDocument(), changed.viewportCenterInDocument())
    }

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

        assertEquals(255f, bounds.right - bounds.left, 0.001f)
        assertEquals(127.5f, bounds.bottom - bounds.top, 0.001f)
        assertTrue(bounds.left >= 0f)
        assertTrue(bounds.top >= 100f)
        assertTrue(bounds.right <= 800f)
        assertTrue(bounds.bottom <= 1100f)
    }

    @Test
    fun syncEmbedWidgetsWithWorkspace_onlyReplacesEmbedGeometry() {
        val workspacePoint = GeoObject.Point(3.0, 4.0)
        val embed = MathWidget(
            id = 1L,
            geoObjects = listOf(GeoObject.Point(0.0, 0.0)),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )
        val noteWidget = MathWidget(
            id = 2L,
            geoObjects = listOf(GeoObject.Point(7.0, 8.0)),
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
    fun workspaceDetection_treatsLegacyPageZeroAsWorkspaceForCompatibility() {
        val legacyPageZero = MathWidget(pageIndex = 0, storageRole = MathWidgetStorageRole.LEGACY)
        val workspace = MathWidget(pageIndex = 0, storageRole = MathWidgetStorageRole.WORKSPACE)

        assertTrue(legacyPageZero.isWorkspaceWidgetForMathPage())
        assertTrue(workspace.isWorkspaceWidgetForMathPage())
        assertFalse(legacyPageZero.isRenderableOnMainNote())
        assertFalse(workspace.isRenderableOnMainNote())
        assertNull(legacyPageZero.notePageIndexForCanvas())
    }

    @Test
    fun upsertMathEmbedWidget_addsNewEmbedFromLatestWorkspaceWidgets() {
        val workspacePoint = GeoObject.Point(3.0, 4.0)
        val workspaceWidget = MathWidget(
            id = 10L,
            geoObjects = listOf(workspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
        )
        val noteWidget = MathWidget(
            id = 11L,
            geoObjects = listOf(GeoObject.Point(7.0, 8.0)),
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
        assertTrue(embed.gridVisible)
        assertTrue(embed.axisVisible)
    }

    @Test
    fun upsertMathEmbedWidget_keepsAnExplicitlyEmptyWorkspacePageEmpty() {
        val otherPagePoint = GeoObject.Point(3.0, 4.0)
        val otherPageWidget = MathWidget(
            id = 12L,
            geoObjects = listOf(otherPagePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            workspaceId = 7L,
            workspacePageId = 11L,
        )
        val payload = MathEmbedInsertPayload(
            returnTarget = MathEmbedReturnTarget(
                noteId = 1L,
                notePageIndex = 1,
                workspaceId = 7L,
                workspacePageId = 12L,
                viewportCenterDocumentX = 500f,
                viewportCenterDocumentY = 500f,
            ),
            selectedRectLeft = -2f,
            selectedRectTop = -3f,
            selectedRectRight = 3f,
            selectedRectBottom = 4f,
        )

        val result = upsertMathEmbedWidget(
            widgets = listOf(otherPageWidget),
            payload = payload,
            notePageRect = rect(0f, 0f, 1000f, 1000f),
            visibleDocumentRect = rect(0f, 0f, 1000f, 1000f),
        )

        val embed = result.widgets.single { it.id == result.selectedWidgetId }
        assertTrue(embed.geoObjects.isEmpty())
        assertTrue(embed.embedSourceMissing)
        assertEquals(7L, embed.workspaceId)
        assertEquals(12L, embed.workspacePageId)
    }

    @Test
    fun upsertMathEmbedWidget_updatesExistingEmbedInsteadOfAddingDuplicate() {
        val workspacePoint = GeoObject.Point(9.0, 10.0)
        val workspaceWidget = MathWidget(
            id = 20L,
            geoObjects = listOf(workspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
        )
        val existingEmbedBounds = rect(10f, 20f, 210f, 220f)
        val existingEmbed = MathWidget(
            id = 21L,
            geoObjects = listOf(GeoObject.Point(0.0, 0.0)),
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
        assertEquals(-2f, updatedEmbed.contentViewport?.left ?: Float.NaN, 0.001f)
        assertEquals(3f, updatedEmbed.contentViewport?.right ?: Float.NaN, 0.001f)
        assertEquals(existingEmbedBounds.left, updatedEmbed.bounds.left, 0.001f)
        assertEquals(existingEmbedBounds.top, updatedEmbed.bounds.top, 0.001f)
        assertTrue(updatedEmbed.gridVisible)
        assertTrue(updatedEmbed.axisVisible)
    }


    @Test
    fun syncEmbedWidgetsWithWorkspaceWidgets_usesWorkspacePageScopeForEmbeds() {
        val firstWorkspacePoint = GeoObject.Point(1.0, 1.0)
        val secondWorkspacePoint = GeoObject.Point(2.0, 2.0)
        val thirdWorkspacePoint = GeoObject.Point(3.0, 3.0)
        val firstWorkspace = MathWidget(
            id = 31L,
            geoObjects = listOf(firstWorkspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val secondWorkspace = MathWidget(
            id = 32L,
            geoObjects = listOf(secondWorkspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val thirdWorkspace = MathWidget(
            id = 34L,
            geoObjects = listOf(thirdWorkspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 1,
        )
        val embed = MathWidget(
            id = 33L,
            geoObjects = listOf(GeoObject.Point(0.0, 0.0)),
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
            embedSourceWorkspacePageIndex = 0,
            embedSourceWidgetIds = listOf(999L),
        )

        val resolved = syncEmbedWidgetsWithWorkspaceWidgets(
            widgets = listOf(firstWorkspace, secondWorkspace, thirdWorkspace, embed),
            workspaceWidgets = listOf(firstWorkspace, secondWorkspace, thirdWorkspace),
        )

        val resolvedEmbed = resolved.single { it.id == embed.id }
        assertEquals(2, resolvedEmbed.geoObjects.size)
        assertSame(firstWorkspacePoint, resolvedEmbed.geoObjects[0])
        assertSame(secondWorkspacePoint, resolvedEmbed.geoObjects[1])
        assertFalse(resolvedEmbed.embedSourceMissing)
    }

    @Test
    fun resolveMathEmbedWidgets_preservesDisplayModePerSourceWidget() {
        val alwaysPoint = GeoObject.Point(1.0, 2.0)
        val hiddenFunction = GeoObject.FunctionGraph("x", "x")
        val alwaysSource = MathWidget(
            id = 61L,
            geoObjects = listOf(alwaysPoint),
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val hiddenSource = MathWidget(
            id = 62L,
            geoObjects = listOf(hiddenFunction),
            measurementDisplayMode = MathMeasurementDisplayMode.OFF,
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val embed = MathWidget(
            id = 63L,
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
            embedSourceWorkspacePageIndex = 0,
        )

        val resolved = resolveMathEmbedWidgets(listOf(alwaysSource, hiddenSource, embed)).single { it.id == embed.id }
        val displayWidgets = resolved.measurementDisplayWidgets()

        assertEquals(listOf(61L, 62L), resolved.embedSourceWidgetIds)
        assertEquals(2, displayWidgets.size)
        assertEquals(MathMeasurementDisplayMode.ALWAYS_ON, displayWidgets[0].measurementDisplayMode)
        assertSame(alwaysPoint, displayWidgets[0].geoObjects.single())
        assertEquals(MathMeasurementDisplayMode.OFF, displayWidgets[1].measurementDisplayMode)
        assertSame(hiddenFunction, displayWidgets[1].geoObjects.single())
    }

    @Test
    fun resolveMathEmbedWidgets_marksExplicitEmbedMissingWhenWorkspaceIsGone() {
        val embed = MathWidget(
            id = 41L,
            geoObjects = listOf(GeoObject.Point(0.0, 0.0)),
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
            geoObjects = listOf(GeoObject.Point(5.0, 6.0)),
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
        assertTrue(embed.gridVisible)
        assertTrue(embed.axisVisible)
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
