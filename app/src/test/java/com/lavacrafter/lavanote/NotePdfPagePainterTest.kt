package com.lavacrafter.notes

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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotePdfPagePainterTest {

    @Test
    fun resolveRenderableMathWidgetsForPage_resolvesEmbedsAgainstWorkspaceAndFiltersByPage() {
        val workspacePoint = GeoObject.Point(x = 50f, y = 50f, radius = 18f, color = Color.RED)
        val workspaceWidget = MathWidget(
            id = 100L,
            geoObjects = listOf(workspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val embedOnPageZero = MathWidget(
            id = 101L,
            geoObjects = listOf(GeoObject.Point(x = 50f, y = 50f, radius = 18f, color = Color.BLUE)),
            bounds = RectF(40f, 40f, 160f, 160f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            pageIndex = notePageIndexToStoredMathPageIndex(0),
            embedSourceWorkspacePageIndex = 0,
            embedSourceWidgetIds = listOf(workspaceWidget.id),
        )
        val embedOnPageOne = embedOnPageZero.copy(
            id = 102L,
            pageIndex = notePageIndexToStoredMathPageIndex(1),
        )

        val resolved = resolveRenderableMathWidgetsForPage(
            mathWidgets = listOf(workspaceWidget, embedOnPageZero, embedOnPageOne),
            pageIndex = 0,
            pageRect = RectF(0f, 0f, 200f, 200f),
        )

        assertEquals(2, resolved.size)
        assertEquals(listOf(embedOnPageZero.id, embedOnPageOne.id), resolved.map { it.id })
        assertSame(workspacePoint, resolved.first().geoObjects.single())
    }

    @Test
    fun resolveRenderableMathWidgetsForPage_filtersEmbedsByBoundsIntersection() {
        val workspaceWidget = MathWidget(
            id = 200L,
            geoObjects = listOf(GeoObject.Point(x = 50f, y = 50f, radius = 18f, color = Color.RED)),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val visibleEmbed = MathWidget(
            id = 201L,
            bounds = RectF(150f, 150f, 260f, 260f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            pageIndex = notePageIndexToStoredMathPageIndex(0),
            embedSourceWorkspacePageIndex = 0,
        )
        val hiddenEmbed = visibleEmbed.copy(
            id = 202L,
            bounds = RectF(220f, 220f, 320f, 320f),
        )

        val resolved = resolveRenderableMathWidgetsForPage(
            mathWidgets = listOf(workspaceWidget, visibleEmbed, hiddenEmbed),
            pageIndex = 0,
            pageRect = RectF(0f, 0f, 200f, 200f),
        )

        assertEquals(listOf(visibleEmbed.id), resolved.map { it.id })
    }
}
