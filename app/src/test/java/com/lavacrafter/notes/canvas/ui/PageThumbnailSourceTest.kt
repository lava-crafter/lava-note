// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathCoordinateSettings
import com.lavacrafter.notes.math.MathEmbedDisplaySource
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageThumbnailSourceTest {
    private val lined = PageContentData(
        pageId = 1L, pageIndex = 0, pageSize = PageSizeData(100f, 100f), background = PageBackgroundData(kind = PageBackgroundKind.LINED),
    )
    private val blank = PageContentData(pageId = 2L, pageIndex = 1, pageSize = PageSizeData(100f, 100f))
    private val pages = mutableListOf(lined, blank)
    private val layout = PageLayout.build(pages.toList(), 100f, 100f, 0f)
    private val embed = MathWidget(
        id = 7L, bounds = RectF(10f, 10f, 90f, 90f), notePageId = 1L, storageRole = MathWidgetStorageRole.EMBED,
        embedDisplaySources = listOf(source("A")),
    )

    @Test
    fun anEmbedWhoseSourcePageChangedChangesTheMarks() {
        val before = page(listOf(embed))
        assertEquals("the same embed loaded again", marks(before), marks(page(listOf(embed.copy()))))
        listOf(
            embed.copy(embedCoordinates = MathCoordinateSettings(polar = true)),
            embed.copy(embedDisplaySources = listOf(source("B"))),
            embed.copy(embedSourceMissing = true),
            embed.copy(outdated = true),
        ).forEach { changed ->
            val after = page(listOf(changed))
            assertNotEquals(before.loadedMark(), after.loadedMark())
            assertNotEquals(marks(before).second, marks(after).second)
        }
    }

    @Test
    fun anEmbedOverhangingFromTheNextPageIsMoreThanThePageHasInStorage() {
        val overhanging = embed.copy(notePageId = 2L, pageIndex = 1, bounds = RectF(10f, 80f, 90f, 160f))
        val loaded = page(listOf(overhanging))
        val stored = DocumentPageSnapshot(pageIndex = 0, pageId = 1L)
        assertEquals(1, loaded.loadedContent()?.mathWidgets?.size)
        assertNotEquals(loaded.contentMark(stored), marks(loaded).second)
        assertEquals(loaded.contentMark(stored), marks(page(emptyList())).second)
    }

    @Test
    fun aPageTheEditorLetGoHasNoContent() {
        assertNotNull(page(emptyList()).loadedContent())
        assertNull(page(emptyList(), isStillLoaded = false).loadedContent())
    }

    @Test
    fun aPageMovedAfterTheRowWasComposedKeepsItsOwnBackground() = runBlocking {
        val row = page(emptyList())
        val before = row.draw(DocumentPageSnapshot(pageIndex = 0, pageId = 1L))
        assertNotEquals("a line", Color.WHITE, before.getPixel(50, 32))

        pages.clear()
        pages.addAll(listOf(blank.copy(pageIndex = 0), lined.copy(pageIndex = 1)))
        assertTrue(before.sameAs(row.draw(DocumentPageSnapshot(pageIndex = 0, pageId = 1L))))
    }

    private fun source(label: String) = MathEmbedDisplaySource(
        widgetId = 3L, geoObjects = listOf(GeoObject.Point(1.0, 2.0)),
        measurementDisplayMode = MathMeasurementDisplayMode.OFF, showMeasurements = false, label = label,
    )

    private fun marks(page: SourcePage) = page.loadedMark() to page.contentMark(requireNotNull(page.loadedContent()))

    /** The first page's row. */
    private fun page(math: List<MathWidget>, isStillLoaded: Boolean = true) = SourcePage(
        RuntimeEnvironment.getApplication(),
        PageThumbnailSource(
            noteId = 1L, branchId = "main", pageLayout = layout, pageContents = pages, loadedPageIds = setOf(1L, 2L),
            drawingData = DrawingData(), imageObjects = emptyList(), mathWidgets = math,
            mathRenderConfig = MathRenderConfig.Default, canvasConfig = CanvasConfig(), noteContentFileStore = null, reader = null,
            isStillLoaded = { isStillLoaded },
        ),
        requireNotNull(layout.pageSpecById(1L)),
        widthPx = 100,
    )
}
