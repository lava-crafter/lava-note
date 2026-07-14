package com.lavacrafter.notes.data

import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class NoteContentRepositoryPreviewTest {

    @Test
    fun resolvePreviewMathWidgets_usesResolvedEmbedSourceContent() {
        val workspacePoint = GeoObject.Point(x = 50f, y = 50f, radius = 18f, color = Color.RED)
        val workspaceWidget = MathWidget(
            id = 201L,
            geoObjects = listOf(workspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val embedWidget = MathWidget(
            id = 202L,
            geoObjects = listOf(GeoObject.Point(x = 50f, y = 50f, radius = 18f, color = Color.BLUE)),
            bounds = RectF(40f, 40f, 160f, 160f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            pageIndex = notePageIndexToStoredMathPageIndex(0),
            embedSourceWorkspacePageIndex = 0,
            embedSourceWidgetIds = listOf(workspaceWidget.id),
        )

        val resolved = resolvePreviewMathWidgets(listOf(workspaceWidget, embedWidget))

        assertEquals(1, resolved.size)
        assertEquals(embedWidget.id, resolved.single().id)
        assertSame(workspacePoint, resolved.single().geoObjects.single())
    }
}
