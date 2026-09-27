package com.lavacrafter.notes.data

import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentSessionTest {
    private val pages = (1L..4L).mapIndexed { index, id -> PageContentData(pageId = id, pageIndex = index) }

    @Test
    fun `multi-pane demand is unioned and fast motion loads only landing page`() = runBlocking {
        val loads = mutableListOf<Long>()
        val session = session(loads)

        session.updateDemand(DocumentPageDemand("pane-a", setOf(2L)))
        assertEquals(setOf(1L, 2L, 3L), readyIds(session))

        session.updateDemand(
            DocumentPageDemand(
                ownerId = "pane-b",
                visiblePageIds = setOf(1L),
                predictedLandingPageIds = setOf(4L),
                motion = DocumentViewportMotion.FastFling,
            ),
        )
        assertEquals(setOf(1L, 2L, 3L, 4L), readyIds(session))

        session.removeDemand("pane-a")
        assertEquals(setOf(4L), readyIds(session))
        assertTrue(1L !in loads.drop(3))
    }

    @Test
    fun `slow cross-page pan loads visible and one neighbor while fast fling skips intermediate pages`() = runBlocking {
        val loads = mutableListOf<Long>()
        val session = session(loads)
        session.updateDemand(DocumentPageDemand("pane", setOf(1L), motion = DocumentViewportMotion.FastFling))
        assertEquals(setOf(1L), readyIds(session))

        val crossing = session.updateDemand(
            DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.SlowPan),
        )
        assertEquals(setOf(1L, 2L, 3L), crossing.readyPages.mapTo(hashSetOf()) { it.pageId })
        assertEquals(listOf(1L, 2L, 3L), loads)
        session.updateDemand(DocumentPageDemand(
            "pane", setOf(4L), predictedLandingPageIds = setOf(4L),
            motion = DocumentViewportMotion.FastFling,
        ))
        assertEquals(setOf(4L), readyIds(session))
        session.updateDemand(DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.SlowPan))
        assertEquals(setOf(1L, 2L, 3L), readyIds(session))
    }

    @Test
    fun `pinned page survives eviction and reloads after unpin`() = runBlocking {
        val loads = mutableListOf<Long>()
        val session = session(loads)
        session.updateDemand(
            DocumentPageDemand(
                ownerId = "pane",
                visiblePageIds = emptySet(),
                motion = DocumentViewportMotion.Background,
                pins = mapOf(DocumentPagePinReason.UndoRedo to setOf(2L)),
            ),
        )

        assertEquals(setOf(2L), readyIds(session))
        assertTrue(session.evictUnpinned().isEmpty())

        val unpinned = session.updateDemand(
            DocumentPageDemand("pane", emptySet(), motion = DocumentViewportMotion.Background),
        )
        assertEquals(setOf(2L), unpinned.evictedPageIds)
        session.updateDemand(
            DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.PowerSaver),
        )
        assertEquals(2, loads.count { it == 2L })
    }

    @Test
    fun `manifest revision invalidates a ready page`() = runBlocking {
        val loads = mutableListOf<Long>()
        var revision = 1L
        val session = PageBackedDocumentSession(
            noteId = 9L,
            branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", revision, pages, listOf(defaultNoteBranch()), 0) },
            pageLoader = { _, pageId ->
                loads += pageId
                DocumentPageSnapshot(pageIndex = pages.single { it.pageId == pageId }.pageIndex, pageId = pageId)
            },
        )
        val demand = DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.PowerSaver)
        session.updateDemand(demand)
        revision += 1L

        session.updateDemand(demand)

        assertEquals(2, loads.count { it == 2L })
    }

    @Test
    fun `closed session reports lifecycle-specific failure`() {
        val session = session(mutableListOf())
        session.close()

        assertThrows(DocumentSessionClosedException::class.java) {
            runBlocking {
                session.updateDemand(DocumentPageDemand("stale-pane", setOf(1L)))
            }
        }
    }

    @Test
    fun `math refresh updates cached embed points without replacing unrelated page data`() = runBlocking {
        val ink = Stroke(
            id = 5,
            brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            pageIndex = 0,
            pageId = 1L,
        )
        var diskStrokes = listOf(ink)
        val image = ImageObjectData(
            id = 99L, pageId = 1L, pageIndex = 0, sourcePath = "image.png",
            xOnPage = 1f, yOnPage = 1f, width = 2f, height = 2f,
        )
        var diskImage = image
        val oldPoint = GeoObject.Point(1.0, 1.0)
        val newPoint = GeoObject.Point(2.0, 2.0)
        var points = listOf(oldPoint)
        val session = PageBackedDocumentSession(
            noteId = 9L,
            branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            pageLoader = { _, pageId ->
                DocumentPageSnapshot(
                    pageId = pageId,
                    pageIndex = pages.single { it.pageId == pageId }.pageIndex,
                    strokes = diskStrokes,
                    imageObjects = listOf(diskImage),
                    mathWidgets = listOf(MathWidget(id = 1L, geoObjects = points)),
                )
            },
        )
        session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0))
        diskStrokes = emptyList()
        points = listOf(oldPoint, newPoint)
        diskImage = image.copy(sourcePath = "changed.png")

        assertEquals(listOf(oldPoint), session.loadPagesForAggregate(setOf(1L)).single().mathWidgets.single().geoObjects)
        val refreshed = session.refreshMathWidgets(setOf(1L)).single()
        assertEquals(points, refreshed.mathWidgets.single().geoObjects)
        assertSame(image, refreshed.imageObjects.single())
        assertSame(ink, refreshed.strokes.single())
        assertEquals(points, session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0))
            .readyPages.single().mathWidgets.single().geoObjects)
        session.close()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    private fun session(loads: MutableList<Long>) = PageBackedDocumentSession(
        noteId = 9L,
        branchId = "main",
        manifestLoader = {
            NoteManifest(9L, "main", 1L, pages, listOf(defaultNoteBranch()), 0)
        },
        pageLoader = { _, pageId ->
            loads += pageId
            val page = pages.single { it.pageId == pageId }
            DocumentPageSnapshot(pageId = pageId, pageIndex = page.pageIndex, pageContent = page)
        },
        maxMaterializedBytes = Long.MAX_VALUE,
    )

    private fun readyIds(session: DocumentSession): Set<Long> = session.pageStates()
        .filterValues { it is DocumentPageState.Ready }
        .keys
}
