// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileNativeModelIsolationOwnerTest {
    private val raw = (1..2).map { id -> StrokeData(id, listOf(
        PointData(1f, 2f, .5f, 0), PointData(3f, 4f, .5f, 8)), 0, .6f, 0, pageIndex = 0, pageId = 10) }
    private val digest = ProfileNativeModelIsolationOwner.idsSha256(listOf(1, 2))

    private fun model(id: Int): Stroke {
        // Only reference-lifetime tests: never enter an Ink native constructor in the JVM.
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val ink = (field.get(null) as sun.misc.Unsafe).allocateInstance(InkStroke::class.java) as InkStroke
        return Stroke(id, Brush(ToolType.PEN, 0, .6f), ink, points = listOf(
            StrokePoint(1f, 2f, .5f, 0), StrokePoint(3f, 4f, .5f, 8)), pageIndex = 0, pageId = 10)
    }

    private class Session(strokes: List<Stroke>, val throwLoad: Boolean = false, val throwClose: Boolean = false) : DocumentSession {
        val page = DocumentPageSnapshot(0, 10, strokes = strokes)
        val manifest = NoteManifest(1, "main", 1, emptyList(), emptyList(), 0)
        var closed = 0
        var demand: DocumentPageDemand? = null
        private var states: Map<Long, DocumentPageState> = emptyMap()
        override suspend fun manifest(refresh: Boolean) = manifest
        override suspend fun updateDemand(demand: DocumentPageDemand): DocumentMaterialization {
            this.demand = demand
            if (throwLoad) error("load failure")
            states = mapOf(10L to DocumentPageState.Ready(page, 1, 1))
            return DocumentMaterialization(manifest, listOf(page), states)
        }
        override fun close() { closed++; states = emptyMap(); if (throwClose) error("close failure") }
        override fun pageStates() = states
        override fun estimatedMaterializedBytes() = 0L
        override suspend fun removeDemand(ownerId: String): DocumentMaterialization = error("unexpected")
        override suspend fun loadPagesForAggregate(pageIds: Set<Long>): List<DocumentPageSnapshot> = error("unexpected")
        override suspend fun refreshMathWidgets(pageIds: Set<Long>): List<DocumentPageSnapshot> = error("unexpected")
        override suspend fun evictUnpinned(): Set<Long> = error("unexpected")
    }

    private suspend fun load(session: DocumentSession) = ProfileNativeModelIsolationOwner.acquire(
        ProfileNativeModelIsolationArm.MATERIALIZED_MODEL, 1, "main", 10, 2, digest, "owner",
        decode = { error("model arm must not call the raw-data arm") }, openSession = { session })

    @Test fun decodedArmDoesNotOpenASessionAndDropsItsResult() = runBlocking {
        var calls = 0
        val owner = ProfileNativeModelIsolationOwner.acquire(ProfileNativeModelIsolationArm.DECODED_DATA,
            1, "main", 10, 2, digest, "owner", decode = { calls++; raw }, openSession = { error("unexpected") })
        assertEquals(1, calls)
        assertEquals(2, owner.describe()["decodedRows"])
        assertEquals(0, owner.describe()["sdkModelRows"])
        try { owner.modelStrokesForDiagnostic(); fail("raw arm must not expose SDK models") } catch (_: IllegalStateException) { }
        assertTrue(owner.retainsPayload())
        owner.close(); owner.close()
        assertFalse(owner.retainsPayload())
        assertNull(owner.sessionReadyPagesAfterClose)
    }

    @Test fun productionModelDemandIsOnePageAndCloseDropsAllDriverResults() = runBlocking {
        val session = Session(listOf(model(1), model(2)))
        val owner = load(session)
        assertEquals(setOf(10L), session.demand!!.visiblePageIds)
        assertEquals(0, session.demand!!.adjacentPageCount)
        assertEquals(2, owner.describe()["sdkModelRows"])
        assertEquals(0, owner.describe()["decodedRows"])
        assertEquals(digest, owner.describe()["strokeIdsSha256"])
        assertSame(session.page.strokes, owner.modelStrokesForDiagnostic())
        owner.close(); owner.close()
        assertFalse(owner.retainsPayload())
        assertEquals(1, session.closed)
        assertEquals(0, owner.sessionReadyPagesAfterClose)
        try { owner.describe(); fail("closed results must not be readable") } catch (_: IllegalStateException) { }
        try { owner.modelStrokesForDiagnostic(); fail("closed model must not be borrowed") } catch (_: IllegalStateException) { }
    }

    @Test fun wrongOrDuplicateIdsAreRejectedWithoutSkippingClose() = runBlocking {
        for (ids in listOf(listOf(1, 3), listOf(1, 1))) {
            val session = Session(ids.map(::model))
            val owner = load(session)
            try { owner.describe(); fail("wrong input") } catch (_: IllegalArgumentException) { }
            finally { owner.close() }
            assertEquals(1, session.closed)
            assertFalse(owner.retainsPayload())
        }
    }

    @Test fun missingPointsAreNotSilentlyTreatedAsMatchingInput() = runBlocking {
        val session = Session(listOf(model(1).copy(points = emptyList()), model(2)))
        val owner = load(session)
        try { owner.describe(); fail("missing points") } catch (_: IllegalArgumentException) { }
        finally { owner.close() }
        assertFalse(owner.retainsPayload())
    }

    @Test fun failedDemandClosesTheSessionAndPreservesTheOriginalError() = runBlocking {
        val session = Session(emptyList(), throwLoad = true, throwClose = true)
        try { load(session); fail("expected load failure") } catch (e: IllegalStateException) {
            assertEquals("load failure", e.message)
            assertEquals("close failure", e.suppressed.single().message)
        }
        assertEquals(1, session.closed)
    }

    @Test fun failedCloseStillDropsEveryDriverReference() = runBlocking {
        val session = Session(listOf(model(1), model(2)), throwClose = true)
        val owner = load(session)
        try { owner.close(); fail("expected close failure") } catch (_: IllegalStateException) { }
        assertFalse(owner.retainsPayload())
        owner.close()
        assertEquals(1, session.closed)
    }

    @Test fun productionSessionCompletesOnlyAfterTheTargetPageHasMaterialized() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val loaded = mutableListOf<Long>()
        val pages = listOf(10L, 11L).mapIndexed { index, id -> PageContentData(pageId = id, pageIndex = index) }
        val session = PageBackedDocumentSession(1, "main",
            manifestLoader = { NoteManifest(1, "main", 1, pages, emptyList(), 0) },
            pageLoader = { _, id ->
                loaded += id
                entered.complete(Unit)
                release.await()
                DocumentPageSnapshot(0, id, strokes = listOf(model(1), model(2)))
            })
        val pending = async { load(session) }
        entered.await()
        assertFalse(pending.isCompleted)
        release.complete(Unit)
        val owner = pending.await()
        try {
            assertEquals(listOf(10L), loaded)
            assertEquals(2, owner.describe()["sdkModelRows"])
        } finally { owner.close() }
        assertFalse(owner.retainsPayload())
        assertEquals(0, owner.sessionReadyPagesAfterClose)
    }
}
