package com.lavacrafter.notes.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
