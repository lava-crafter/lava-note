// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.performance.CanvasMeasurementRecorder
import com.lavacrafter.notes.performance.PageDemandProbe
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        // 3 was already ready next to the landing page, so it stays; nothing new loads.
        assertEquals(setOf(3L, 4L), readyIds(session))
        assertEquals(listOf(2L, 1L, 3L, 4L), loads)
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
        // The fling loads only its landing page; ready 3 beside it stays, 1 and 2 leave.
        assertEquals(setOf(3L, 4L), readyIds(session))
        assertEquals(listOf(1L, 2L, 3L, 4L), loads)
        session.updateDemand(DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.SlowPan))
        assertEquals(setOf(1L, 2L, 3L), readyIds(session))
    }

    @Test
    fun `a brief fast pass keeps the ready neighbours a pane already shows and loads none`() = runBlocking {
        val loads = mutableListOf<Long>()
        val session = session(loads)
        val demand = DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.SlowPan)
        session.updateDemand(demand)
        // A pan's first sample has no velocity yet, so it is fast until the next one.
        val fast = session.updateDemand(demand.copy(motion = DocumentViewportMotion.FastFling))
        assertEquals(listOf(1L, 2L, 3L), fast.readyPages.map { it.pageId })
        assertTrue(fast.evictedPageIds.isEmpty())
        session.updateDemand(demand.copy(visiblePageIds = setOf(3L)))
        assertEquals(listOf(2L, 1L, 3L, 4L), loads)

        // A fast pass loads no neighbour from storage: ready 3 stays, 2 leaves.
        session.updateDemand(demand.copy(visiblePageIds = setOf(4L), motion = DocumentViewportMotion.FastFling))
        assertEquals(setOf(3L, 4L), readyIds(session))
        assertEquals(listOf(2L, 1L, 3L, 4L), loads)
    }

    @Test
    fun `a fast pass shows a warm neighbour again before it scrolls in but reads none from storage`() = runBlocking {
        val loads = mutableListOf<Long>()
        var contentRevision = 1L
        val session = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", contentRevision, pages, listOf(defaultNoteBranch()), 0) },
            pageLoader = { _, pageId ->
                loads += pageId
                DocumentPageSnapshot(pageId = pageId, pageIndex = pages.single { it.pageId == pageId }.pageIndex)
            },
        )
        val demand = DocumentPageDemand("pane", setOf(1L), motion = DocumentViewportMotion.SlowPan)
        session.updateDemand(demand)
        session.updateDemand(demand.copy(visiblePageIds = setOf(4L)))
        assertEquals(setOf(3L, 4L), readyIds(session))

        // Flinging back onto 3: warm 2 is published before it enters, ready 4 stays.
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        val probe = PageDemandProbe(recorder, emptyMap(), clock = { 0L })
        val fast = withContext(probe) {
            session.updateDemand(demand.copy(visiblePageIds = setOf(3L), motion = DocumentViewportMotion.FastFling))
        }
        probe.finish("applied")
        assertEquals(listOf(2L, 3L, 4L), fast.readyPages.map { it.pageId })
        assertEquals(listOf(1L, 2L, 4L, 3L), loads)
        @Suppress("UNCHECKED_CAST")
        val pass = (recorder.snapshot()["pageDemands"] as List<Map<String, Any?>>).single()
        @Suppress("UNCHECKED_CAST")
        assertEquals(listOf(2L to "warm"), (pass["pageLoads"] as List<Map<String, Any?>>).map { it["pageId"] to it["source"] })

        // After a content change a warm page needs a read, so a fast pass leaves it unloaded.
        session.updateDemand(demand.copy(visiblePageIds = setOf(4L)))
        assertEquals(setOf(3L, 4L), readyIds(session))
        contentRevision += 1L
        session.updateDemand(demand.copy(visiblePageIds = setOf(4L), motion = DocumentViewportMotion.FastFling))
        assertEquals(setOf(4L), readyIds(session))
        session.updateDemand(demand.copy(visiblePageIds = setOf(3L), motion = DocumentViewportMotion.FastFling))
        assertEquals(setOf(3L, 4L), readyIds(session))
        assertEquals(listOf(1L, 2L, 4L, 3L, 4L, 3L), loads)
    }

    @Test
    fun `page demand probe in the context times the session lock, manifest and each page load`() = runBlocking {
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        var now = 0L
        val probe = PageDemandProbe(recorder, mapOf("ownerId" to "pane"), clock = { now += 10L; now })
        val session = session(mutableListOf())

        withContext(probe) { session.updateDemand(DocumentPageDemand("pane", setOf(2L))) }
        // Without the probe in the context the session records nothing.
        session.updateDemand(DocumentPageDemand("pane", setOf(3L)))
        probe.finish("applied")

        @Suppress("UNCHECKED_CAST")
        val pass = (recorder.snapshot()["pageDemands"] as List<Map<String, Any?>>).single()
        @Suppress("UNCHECKED_CAST")
        val stages = pass["stages"] as List<Map<String, Any?>>
        assertEquals(listOf("session-locked", "manifest-loaded"), stages.map { it["stage"] })
        @Suppress("UNCHECKED_CAST")
        val loads = pass["pageLoads"] as List<Map<String, Any?>>
        // The visible page loads before its neighbours.
        assertEquals(listOf(2L, 1L, 3L), loads.map { it["pageId"] })
        assertTrue(loads.all { (it["durationNanos"] as Long) > 0L && it["source"] == "storage" && it["estimatedBytes"] == 512L })
        assertEquals(mapOf("warmPageIds" to emptyList<Long>(), "warmBytes" to 0L, "readyBytes" to 1_536L), pass["retention"])
    }

    @Test
    fun `a page that left the demand returns from the warm tier without a storage read`() = runBlocking {
        val loads = mutableListOf<Long>()
        val session = session(loads)
        val demand = DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0)
        session.updateDemand(demand)

        val away = session.updateDemand(demand.copy(visiblePageIds = setOf(3L)))
        // Warm pages are not published: panes only receive what is demanded.
        assertEquals(setOf(1L), away.evictedPageIds)
        assertEquals(listOf(3L), away.readyPages.map { it.pageId })
        assertEquals(1_024L, session.estimatedMaterializedBytes())

        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        val probe = PageDemandProbe(recorder, emptyMap(), clock = { 0L })
        val back = withContext(probe) { session.updateDemand(demand) }
        probe.finish("applied")
        assertEquals(listOf(1L), back.readyPages.map { it.pageId })
        assertEquals(listOf(1L, 3L), loads)
        @Suppress("UNCHECKED_CAST")
        val pass = (recorder.snapshot()["pageDemands"] as List<Map<String, Any?>>).single()
        @Suppress("UNCHECKED_CAST")
        assertEquals(listOf("warm"), (pass["pageLoads"] as List<Map<String, Any?>>).map { it["source"] })
        assertEquals(listOf(3L), (pass["retention"] as Map<*, *>)["warmPageIds"])
    }

    @Test
    fun `warm pages use only what the soft cap leaves, least recently shown out first`() = runBlocking {
        val loads = mutableListOf<Long>()
        // Every test page is estimated at 512 bytes: one ready page leaves room for two warm pages.
        val session = session(loads, maxMaterializedBytes = 1_536L)
        val demand = DocumentPageDemand("pane", emptySet(), adjacentPageCount = 0)
        listOf(1L, 2L, 3L, 4L, 3L, 1L, 2L).forEach { pageId ->
            session.updateDemand(demand.copy(visiblePageIds = setOf(pageId)))
            assertTrue(session.estimatedMaterializedBytes() <= 1_536L)
        }
        // 3 came back warm; 1 and 2 had been pushed out by more recently shown pages.
        assertEquals(listOf(1L, 2L, 3L, 4L, 1L, 2L), loads)

        // Protected demand still exceeds the cap rather than degrading, and keeps nothing warm.
        session.updateDemand(demand.copy(visiblePageIds = setOf(1L, 2L, 3L, 4L)))
        assertEquals(2_048L, session.estimatedMaterializedBytes())
        session.updateDemand(demand.copy(visiblePageIds = setOf(1L, 2L, 3L)))
        assertEquals(1_536L, session.estimatedMaterializedBytes())
    }

    @Test
    fun `a demand re-reads the manifest only after the note was written`() = runBlocking {
        var generation = 0L
        var manifestReads = 0
        var pageIds = setOf(1L, 2L)
        val session = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = {
                manifestReads += 1
                NoteManifest(9L, "main", 1L, pages.filter { it.pageId in pageIds }, listOf(defaultNoteBranch()), 0)
            },
            pageLoader = { _, pageId -> DocumentPageSnapshot(pageId = pageId, pageIndex = pages.single { it.pageId == pageId }.pageIndex) },
            writeGeneration = { generation },
        )
        val demand = DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0)
        val opened = session.updateDemand(demand)
        session.updateDemand(demand.copy(visiblePageIds = setOf(2L)))
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        val probe = PageDemandProbe(recorder, emptyMap(), clock = { 0L })
        val returned = withContext(probe) { session.updateDemand(demand) }
        probe.finish("applied")
        assertEquals(1, manifestReads)
        assertSame(opened.manifest, returned.manifest)
        @Suppress("UNCHECKED_CAST")
        val stages = ((recorder.snapshot()["pageDemands"] as List<Map<String, Any?>>).single()["stages"]
            as List<Map<String, Any?>>).map { it["stage"] }
        assertEquals(listOf("session-locked", "manifest-cached"), stages)

        // A write moves the generation, so the next demand sees the page it added.
        pageIds = setOf(1L, 2L, 3L)
        generation += 1L
        val written = session.updateDemand(demand.copy(visiblePageIds = setOf(3L)))
        assertEquals(2, manifestReads)
        assertEquals(listOf(3L), written.readyPages.map { it.pageId })
    }

    @Test
    fun `a write landing during the manifest read makes the next demand read again`() = runBlocking {
        var generation = 0L
        var manifestReads = 0
        val session = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = {
                manifestReads += 1
                // Committed after the session read the generation for this load.
                if (manifestReads == 1) generation += 1L
                NoteManifest(9L, "main", 1L, pages, listOf(defaultNoteBranch()), 0)
            },
            pageLoader = { _, pageId -> DocumentPageSnapshot(pageId = pageId, pageIndex = pages.single { it.pageId == pageId }.pageIndex) },
            writeGeneration = { generation },
        )
        val demand = DocumentPageDemand("pane", setOf(1L))
        repeat(3) { session.updateDemand(demand) }
        assertEquals(2, manifestReads)
    }

    @Test
    fun `pages serve from memory only while ready or warm for an unwritten note`() = runBlocking {
        var generation = 0L
        var contentRevision = 1L
        val session = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", contentRevision, pages, listOf(defaultNoteBranch()), 0) },
            pageLoader = { _, pageId -> DocumentPageSnapshot(pageId = pageId, pageIndex = pages.single { it.pageId == pageId }.pageIndex) },
            writeGeneration = { generation },
        )
        assertFalse(session.servesFromMemory(setOf(1L)))
        val demand = DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0)
        session.updateDemand(demand)
        assertTrue(session.servesFromMemory(setOf(1L)))
        assertFalse(session.servesFromMemory(setOf(1L, 3L)))

        session.updateDemand(demand.copy(visiblePageIds = setOf(3L)))
        // 1 is warm now, 2 was never read.
        assertTrue(session.servesFromMemory(setOf(1L, 3L)))
        assertFalse(session.servesFromMemory(setOf(2L)))

        // A write may change what the next manifest read retires.
        generation += 1L
        assertFalse(session.servesFromMemory(setOf(1L, 3L)))
        session.updateDemand(demand.copy(visiblePageIds = setOf(3L)))
        assertTrue(session.servesFromMemory(setOf(1L, 3L)))

        // After a content change the warm page is only a reuse offer.
        contentRevision += 1L
        generation += 1L
        session.updateDemand(demand.copy(visiblePageIds = setOf(3L)))
        assertTrue(session.servesFromMemory(setOf(3L)))
        assertFalse(session.servesFromMemory(setOf(1L)))

        session.close()
        assertFalse(session.servesFromMemory(setOf(3L)))
        // Without a write generation every demand re-reads the manifest, so nothing is promised.
        val unversioned = session(mutableListOf())
        unversioned.updateDemand(demand)
        assertFalse(unversioned.servesFromMemory(setOf(1L)))
    }

    @Test
    fun `after a content change a warm page is reloaded with its strokes offered for reuse`() = runBlocking {
        var contentRevision = 1L
        val strokes = listOf(stroke(1), stroke(2))
        val offers = mutableListOf<List<Stroke>>()
        val session = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", contentRevision, pages, listOf(defaultNoteBranch()), 0) },
            pageLoader = { _, pageId -> DocumentPageSnapshot(pageIndex = 1, pageId = pageId, strokes = if (pageId == 2L) strokes else emptyList()) },
            pageReloader = { _, pageId, reusable ->
                offers += reusable
                DocumentPageSnapshot(pageIndex = 1, pageId = pageId, strokes = reusable)
            },
        )
        val demand = DocumentPageDemand("pane", setOf(2L), adjacentPageCount = 0)
        val shown = session.updateDemand(demand).readyPages.single()
        session.updateDemand(demand.copy(visiblePageIds = setOf(4L)))
        assertSame(shown, session.updateDemand(demand).readyPages.single())
        assertTrue(offers.isEmpty())

        session.updateDemand(demand.copy(visiblePageIds = setOf(4L)))
        contentRevision += 1L
        val reloaded = session.updateDemand(demand).readyPages.single()
        assertEquals(listOf(strokes), offers)
        assertSame(strokes, reloaded.strokes)
    }

    @Test
    fun `math refresh, hiding every pane and closing drop warm pages`() = runBlocking {
        val loads = mutableListOf<Long>()
        val retained = mutableListOf<DocumentPageSnapshot>()
        val session = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", 1L, pages, listOf(defaultNoteBranch()), 0) },
            pageLoader = { _, pageId ->
                loads += pageId
                DocumentPageSnapshot(pageId = pageId, pageIndex = pages.single { it.pageId == pageId }.pageIndex)
            },
            mathWidgetLoader = { _, _ -> emptyList() },
            onRetainPageModels = { retained += it },
        )
        val demand = DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0)
        session.updateDemand(demand)
        session.updateDemand(demand.copy(visiblePageIds = setOf(3L)))
        session.refreshMathWidgets(setOf(3L))
        session.updateDemand(demand)
        assertEquals(listOf(1L, 3L, 1L), loads)

        session.updateDemand(demand.copy(visiblePageIds = setOf(3L), motion = DocumentViewportMotion.Background))
        assertEquals(0L, session.estimatedMaterializedBytes())
        session.updateDemand(demand.copy(visiblePageIds = setOf(3L)))
        session.updateDemand(demand)
        assertEquals(listOf(1L, 3L, 1L, 3L, 1L), loads)

        // Page 3 is warm now; only the demanded page is handed over for a reopen.
        session.closeRetainingPageModels()
        assertEquals(listOf(1L), retained.map { it.pageId })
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
    fun `hidden pane keeps the pages it shows and loads nothing new`() = runBlocking {
        val loads = mutableListOf<Long>()
        val session = session(loads)
        session.updateDemand(DocumentPageDemand("pane", setOf(2L)))
        assertEquals(setOf(1L, 2L, 3L), readyIds(session))

        val hidden = session.updateDemand(
            DocumentPageDemand("pane", setOf(2L, 4L), motion = DocumentViewportMotion.Background),
        )
        assertEquals(setOf(1L, 3L), hidden.evictedPageIds)
        assertEquals(setOf(2L), readyIds(session))

        session.updateDemand(DocumentPageDemand("pane", setOf(2L), adjacentPageCount = 0))
        assertEquals(1, loads.count { it == 2L })
        assertTrue(4L !in loads)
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
    fun `storage-only revision keeps ready pages and content revision reloads them`() = runBlocking {
        val loads = mutableListOf<Long>()
        var revision = 1L
        var contentRevision = 1L
        val session = PageBackedDocumentSession(
            noteId = 9L,
            branchId = "main",
            manifestLoader = {
                NoteManifest(9L, "main", revision, pages, listOf(defaultNoteBranch()), 0, contentRevision = contentRevision)
            },
            pageLoader = { _, pageId ->
                loads += pageId
                DocumentPageSnapshot(pageIndex = pages.single { it.pageId == pageId }.pageIndex, pageId = pageId)
            },
        )
        val demand = DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.PowerSaver)
        val first = session.updateDemand(demand).readyPages.single()

        revision += 1L
        val afterCompaction = session.updateDemand(demand).readyPages.single()
        assertSame(first, afterCompaction)
        assertEquals(1, loads.count { it == 2L })

        revision += 1L
        contentRevision = revision
        session.updateDemand(demand)
        assertEquals(2, loads.count { it == 2L })
    }

    @Test
    fun `content reload offers previous page strokes and a cancelled reload keeps the offer`() = runBlocking {
        var contentRevision = 1L
        val firstStrokes = listOf(stroke(1), stroke(2))
        val reloadOffers = mutableListOf<List<Stroke>>()
        var cancelNextReload = false
        val session = PageBackedDocumentSession(
            noteId = 9L,
            branchId = "main",
            manifestLoader = {
                NoteManifest(9L, "main", contentRevision, pages, listOf(defaultNoteBranch()), 0)
            },
            pageLoader = { _, pageId ->
                DocumentPageSnapshot(pageIndex = 1, pageId = pageId, strokes = if (pageId == 2L) firstStrokes else emptyList())
            },
            pageReloader = { _, pageId, reusable ->
                reloadOffers += reusable
                if (cancelNextReload) {
                    cancelNextReload = false
                    throw kotlinx.coroutines.CancellationException("superseded by the next edit")
                }
                DocumentPageSnapshot(pageIndex = 1, pageId = pageId, strokes = reusable)
            },
        )
        val demand = DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = 0)
        session.updateDemand(demand)

        contentRevision += 1L
        cancelNextReload = true
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking { session.updateDemand(demand) }
        }
        val reloaded = session.updateDemand(demand).readyPages.single()

        assertEquals(listOf(firstStrokes, firstStrokes), reloadOffers)
        assertSame(firstStrokes, reloaded.strokes)
        session.updateDemand(demand.copy(visiblePageIds = setOf(4L)))
        contentRevision += 1L
        session.updateDemand(demand.copy(visiblePageIds = setOf(4L)))
        // Page 2 was evicted before the change, so only page 4's own strokes are offered.
        assertEquals(listOf(firstStrokes, firstStrokes, emptyList<Stroke>()), reloadOffers)
    }

    @Test
    fun `closing for a reopen hands ready pages over and a new session reuses them`() = runBlocking {
        val strokes = listOf(stroke(1))
        val retained = mutableListOf<DocumentPageSnapshot>()
        val first = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", 1L, pages, listOf(defaultNoteBranch()), 0) },
            pageLoader = { _, pageId -> DocumentPageSnapshot(pageIndex = 1, pageId = pageId, strokes = strokes) },
            onRetainPageModels = { retained += it },
        )
        val demand = DocumentPageDemand("pane", setOf(2L), motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = 0)
        first.updateDemand(demand)
        first.closeRetainingPageModels()
        assertEquals(listOf(2L), retained.map { it.pageId })

        val offered = mutableListOf<List<Stroke>>()
        val second = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", 1L, pages, listOf(defaultNoteBranch()), 0) },
            pageLoader = { _, _ -> error("a retained page must not be rebuilt without its pool") },
            pageReloader = { _, pageId, reusable ->
                offered += reusable
                DocumentPageSnapshot(pageIndex = 1, pageId = pageId, strokes = reusable)
            },
            retainedPageStrokes = { pageId -> retained.firstOrNull { it.pageId == pageId }?.strokes },
        )
        assertSame(strokes, second.updateDemand(demand).readyPages.single().strokes)
        assertEquals(listOf(strokes), offered)
        second.close()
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
        val pageLoads = mutableListOf<Long>()
        val mathLoads = mutableListOf<Long>()
        val session = PageBackedDocumentSession(
            noteId = 9L,
            branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            pageLoader = { _, pageId ->
                pageLoads += pageId
                DocumentPageSnapshot(
                    pageId = pageId,
                    pageIndex = pages.single { it.pageId == pageId }.pageIndex,
                    strokes = diskStrokes,
                    imageObjects = listOf(diskImage),
                    mathWidgets = listOf(MathWidget(id = 1L, geoObjects = points)),
                )
            },
            mathWidgetLoader = { _, pageId ->
                mathLoads += pageId
                listOf(MathWidget(id = 1L, geoObjects = points))
            },
        )
        session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0))
        diskStrokes = emptyList()
        points = listOf(oldPoint, newPoint)
        diskImage = image.copy(sourcePath = "changed.png")

        assertEquals(listOf(oldPoint), session.loadPagesForAggregate(setOf(1L)).single().mathWidgets.single().geoObjects)
        val fullLoadsBeforeRefresh = pageLoads.size
        val refreshed = session.refreshMathWidgets(setOf(1L)).single()
        assertEquals(listOf(1L), mathLoads)
        assertEquals(fullLoadsBeforeRefresh, pageLoads.size)
        assertEquals(points, refreshed.mathWidgets.single().geoObjects)
        assertSame(image, refreshed.imageObjects.single())
        assertSame(ink, refreshed.strokes.single())
        assertEquals(points, session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0))
            .readyPages.single().mathWidgets.single().geoObjects)
        session.close()
    }

    @Test
    fun `math loader failure preserves ready snapshot`() = runBlocking {
        val failure = IllegalStateException("math read failed")
        val session = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            pageLoader = { _, pageId -> DocumentPageSnapshot(pageId = pageId, pageIndex = pages.indexOfFirst { it.pageId == pageId }) },
            mathWidgetLoader = { _, _ -> throw failure },
        )
        session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0))
        val before = session.pageStates().getValue(1L) as DocumentPageState.Ready
        assertSame(failure, assertThrows(IllegalStateException::class.java) { runBlocking { session.refreshMathWidgets(setOf(1L)) } })
        assertSame(before, session.pageStates().getValue(1L))
        session.close()
    }

    @Test
    fun `unloaded math refresh keeps full page fallback`() = runBlocking {
        val loads = mutableListOf<Long>()
        val loaded = DocumentPageSnapshot(pageId = 1L, pageIndex = 0,
            mathWidgets = listOf(MathWidget(id = 7L)))
        val session = PageBackedDocumentSession(
            noteId = 9L, branchId = "main",
            manifestLoader = { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            pageLoader = { _, id -> loads += id; loaded },
            mathWidgetLoader = { _, _ -> throw AssertionError("not ready: must load full page") },
        )
        assertSame(loaded, session.refreshMathWidgets(setOf(1L)).single())
        assertEquals(listOf(1L), loads)
        session.close()
    }

    @Test
    fun `close while manifest loader is suspended prevents manifest publication`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val session = PageBackedDocumentSession(9L, "main", {
            entered.complete(Unit)
            release.await()
            NoteManifest(9L, "main", 1L, pages, emptyList(), 0)
        }, { _, id -> DocumentPageSnapshot(pageId = id, pageIndex = 0) })
        val load = async { runCatching { session.manifest() } }
        entered.await()
        session.close()
        assertTrue(withTimeout(2_000) { load.await() }.exceptionOrNull() is DocumentSessionClosedException)
        release.complete(Unit)
        assertTrue(load.await().exceptionOrNull() is DocumentSessionClosedException)
        assertTrue(session.pageStates().isEmpty())
        assertEquals(null, session.javaClass.getDeclaredField("currentManifest").let {
            it.isAccessible = true
            it.get(session)
        })
    }

    @Test
    fun `close while page loader is suspended prevents ready publication`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val session = PageBackedDocumentSession(9L, "main",
            { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            { _, id -> entered.complete(Unit); release.await(); DocumentPageSnapshot(pageId = id, pageIndex = 0) })
        val load = async { runCatching { session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0)) } }
        entered.await()
        session.close()
        assertTrue(withTimeout(2_000) { load.await() }.exceptionOrNull() is DocumentSessionClosedException)
        release.complete(Unit)
        assertTrue(load.await().exceptionOrNull() is DocumentSessionClosedException)
        assertTrue(session.pageStates().isEmpty())
        assertEquals(0L, session.estimatedMaterializedBytes())
    }

    @Test
    fun `close during failing page load does not republish failed state`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val session = PageBackedDocumentSession(9L, "main",
            { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            { _, _ -> entered.complete(Unit); release.await(); throw IOException("disk") })
        val load = async { runCatching { session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0)) } }
        entered.await(); session.close()
        assertTrue(withTimeout(2_000) { load.await() }.exceptionOrNull() is DocumentSessionClosedException)
        release.complete(Unit)
        assertTrue(load.await().exceptionOrNull() is DocumentSessionClosedException)
        assertTrue(session.pageStates().isEmpty())
    }

    @Test
    fun `one unreadable page fails alone and is retried only after a content change`() = runBlocking {
        val loads = mutableListOf<Long>()
        var contentRevision = 1L
        var broken = true
        var generation = 0L
        val session = PageBackedDocumentSession(9L, "main",
            manifestLoader = { NoteManifest(9L, "main", contentRevision, pages, emptyList(), 0, contentRevision) },
            pageLoader = { _, pageId ->
                loads += pageId
                if (pageId == 2L && broken) throw StorageCorruptionException(java.io.File("shard"), "damaged shard")
                DocumentPageSnapshot(pageId = pageId, pageIndex = pages.single { it.pageId == pageId }.pageIndex)
            },
            writeGeneration = { generation },
        )
        val demand = DocumentPageDemand("pane", setOf(1L, 2L, 3L), adjacentPageCount = 0)

        val first = session.updateDemand(demand)
        assertEquals(setOf(1L, 3L), first.readyPages.mapTo(hashSetOf()) { it.pageId })
        assertTrue((first.states[2L] as DocumentPageState.Failed).cause is StorageCorruptionException)

        session.updateDemand(demand)
        assertEquals("a failed page is not read again for the same content", listOf(1L, 2L, 3L), loads)

        broken = false
        contentRevision = 2L
        generation += 1L
        val repaired = session.updateDemand(demand)
        assertEquals(setOf(1L, 2L, 3L), repaired.readyPages.mapTo(hashSetOf()) { it.pageId })
    }

    @Test
    fun `a page that failed without damage is tried again by the next demand`() = runBlocking {
        val loads = mutableListOf<Long>()
        var failing = true
        val session = PageBackedDocumentSession(9L, "main",
            { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            { _, pageId ->
                loads += pageId
                if (pageId == 2L && failing) throw IOException("transient read error")
                DocumentPageSnapshot(pageId = pageId, pageIndex = pages.single { it.pageId == pageId }.pageIndex)
            },
        )
        val demand = DocumentPageDemand("pane", setOf(1L, 2L), adjacentPageCount = 0)

        val first = session.updateDemand(demand)
        assertTrue(first.states[2L] is DocumentPageState.Failed)

        failing = false
        val second = session.updateDemand(demand)
        assertEquals(listOf(1L, 2L, 2L), loads)
        assertEquals(setOf(1L, 2L), second.readyPages.mapTo(hashSetOf()) { it.pageId })
    }

    @Test
    fun `an error while loading a page propagates and leaves it unloaded`() = runBlocking {
        var failing = true
        val session = PageBackedDocumentSession(9L, "main",
            { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            { _, pageId ->
                if (pageId == 2L && failing) throw OutOfMemoryError("building ink")
                DocumentPageSnapshot(pageId = pageId, pageIndex = pages.single { it.pageId == pageId }.pageIndex)
            },
        )
        val demand = DocumentPageDemand("pane", setOf(1L, 2L), adjacentPageCount = 0)

        assertThrows(OutOfMemoryError::class.java) { runBlocking { session.updateDemand(demand) } }
        assertEquals(DocumentPageState.Unloaded, session.pageStates()[2L])

        failing = false
        val retried = session.updateDemand(demand)
        assertEquals(setOf(1L, 2L), retried.readyPages.mapTo(hashSetOf()) { it.pageId })
    }

    @Test
    fun `close during canceled page load does not republish unloaded state`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val session = PageBackedDocumentSession(9L, "main",
            { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            { _, _ -> entered.complete(Unit); release.await(); throw kotlinx.coroutines.CancellationException("loader") })
        val load = async { runCatching { session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0)) } }
        entered.await(); session.close()
        assertTrue(withTimeout(2_000) { load.await() }.exceptionOrNull() is DocumentSessionClosedException)
        release.complete(Unit)
        assertTrue(load.await().exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertTrue(session.pageStates().isEmpty())
    }

    @Test
    fun `close while math loader is suspended prevents ready snapshot publication`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val session = PageBackedDocumentSession(9L, "main",
            { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            { _, id -> DocumentPageSnapshot(pageId = id, pageIndex = 0) },
            mathWidgetLoader = { _, _ -> entered.complete(Unit); release.await(); listOf(MathWidget(id = 7L)) })
        session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0))
        val refresh = async { runCatching { session.refreshMathWidgets(setOf(1L)) } }
        entered.await(); session.close(); release.complete(Unit)
        assertTrue(refresh.await().exceptionOrNull() is DocumentSessionClosedException)
        assertTrue(session.pageStates().isEmpty())
        assertEquals(0L, session.estimatedMaterializedBytes())
    }

    @Test
    fun `retirement stops a synchronous native row batch without cancelling consumer scope`() = runBlocking {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val rebuilt = AtomicInteger()
        val session = PageBackedDocumentSession(9L, "main",
            { NoteManifest(9L, "main", 1L, pages, emptyList(), 0) },
            { _, pageId ->
                val context = currentCoroutineContext()
                val result = mutableListOf<Int>()
                rebuildCancellablePageRows((1..5000).toList(), result, { context.ensureActive() }) { row ->
                    if (rebuilt.incrementAndGet() == 17) {
                        entered.countDown()
                        check(resume.await(2, TimeUnit.SECONDS))
                    }
                    row
                }
                DocumentPageSnapshot(pageId = pageId, pageIndex = 0)
            })
        val load = async(Dispatchers.Default) { runCatching {
            session.updateDemand(DocumentPageDemand("pane", setOf(1L), adjacentPageCount = 0))
        } }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(2, TimeUnit.SECONDS) })
            session.close()
        } finally { resume.countDown() }
        val failure = withTimeout(2_000) { load.await() }.exceptionOrNull()
        assertTrue(failure is DocumentSessionClosedException)
        assertTrue((failure as DocumentSessionClosedException).cancelledInFlight)
        assertTrue(rebuilt.get() in 17..32)
        assertTrue(currentCoroutineContext().isActive)
        assertTrue(session.pageStates().isEmpty())
    }

    @Test
    fun `retirement cancels a queued operation without starting its page load`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var pageLoads = 0
        val session = PageBackedDocumentSession(9L, "main", {
            entered.complete(Unit); release.await()
            NoteManifest(9L, "main", 1L, pages, emptyList(), 0)
        }, { _, id -> pageLoads++; DocumentPageSnapshot(pageId = id, pageIndex = 0) })
        val metadata = async { runCatching { session.manifest() } }
        entered.await()
        val queued = async { runCatching { session.updateDemand(DocumentPageDemand("pane", setOf(1L))) } }
        yield()
        session.close()
        try {
            assertTrue(withTimeout(2_000) { metadata.await() }.exceptionOrNull() is DocumentSessionClosedException)
            assertTrue(withTimeout(2_000) { queued.await() }.exceptionOrNull() is DocumentSessionClosedException)
            assertEquals(0, pageLoads)
            assertTrue(currentCoroutineContext().isActive)
        } finally { release.complete(Unit) }
    }

    @Test
    fun `caller cancellation remains independent of session lifetime`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val session = PageBackedDocumentSession(9L, "main", {
            entered.complete(Unit); release.await()
            NoteManifest(9L, "main", 1L, pages, emptyList(), 0)
        }, { _, id -> DocumentPageSnapshot(pageId = id, pageIndex = 0) })
        val load = async { session.manifest() }
        entered.await(); load.cancel()
        withTimeout(2_000) { load.join() }
        release.complete(Unit)
        assertEquals(9L, session.manifest().noteId)
        assertTrue(currentCoroutineContext().isActive)
        session.close()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    private fun session(loads: MutableList<Long>, maxMaterializedBytes: Long = Long.MAX_VALUE) = PageBackedDocumentSession(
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
        maxMaterializedBytes = maxMaterializedBytes,
    )

    private fun stroke(id: Int) = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = 0, size = 1f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        pageIndex = 1,
    )

    private fun readyIds(session: DocumentSession): Set<Long> = session.pageStates()
        .filterValues { it is DocumentPageState.Ready }
        .keys
}
