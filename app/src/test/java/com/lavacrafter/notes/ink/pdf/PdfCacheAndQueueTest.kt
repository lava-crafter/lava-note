package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfCacheAndQueueTest {
    private val identity = PdfPageIdentity(7L, "/tmp/simple.pdf", 0)
    private val revision = PdfSourceRevision("/tmp/simple.pdf", 10L, 20L)

    @Test
    fun demandDifferenceDoesNotLetCacheHitsStarveLaterMissingKey() {
        val keys = (0..100).map { highKey(it) }

        val missing = PdfDemandScheduler.missing(
            required = keys.toSet(),
            cached = keys.take(100).toSet(),
            queued = emptySet(),
            rendering = emptySet(),
        )

        assertEquals(setOf(keys[100]), missing)
    }

    @Test
    fun oneQueueDeduplicatesAndPromotesGuardToVisible() {
        val queue = PdfRasterQueue()
        val source = File(identity.sourcePath)
        val guard = request(highKey(0), source)
        val visible = request(highKey(1), source)

        repeat(100) { queue.offer(guard, PdfRasterPriority.GUARD_HIGH, demandRevision = 1L) }
        queue.offer(guard, PdfRasterPriority.VISIBLE_HIGH, demandRevision = 2L)
        queue.offer(visible, PdfRasterPriority.VISIBLE_HIGH, demandRevision = 1L)

        assertEquals(2, queue.size())
        assertEquals(guard.key, queue.poll()?.key)
        assertEquals(visible.key, queue.poll()?.key)
        assertNull(queue.poll())
    }

    @Test
    fun visibleHighTilesAreNotQueuedBehindTheirPageBase() {
        val queue = PdfRasterQueue()
        val source = File(identity.sourcePath)
        val base = request(PdfBaseKey(identity, revision), source)
        val high = request(highKey(0), source)

        queue.offer(base, PdfRasterPriority.VISIBLE_BASE, demandRevision = 1L)
        queue.offer(high, PdfRasterPriority.VISIBLE_HIGH, demandRevision = 1L)

        assertEquals(high.key, queue.poll()?.key)
        assertEquals(base.key, queue.poll()?.key)
    }

    @Test
    fun highCacheEvictsGuardBeforeOlderNonGuard() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfHighTileCache(bitmapBytes(4) * 2L, guard)
        val retained = snapshot(highKey(0))
        val guardSnapshot = snapshot(highKey(1))
        val incoming = snapshot(highKey(2))
        assertEquals(PdfCacheAdmission.ADMITTED, cache.put(retained, emptySet()))
        assertEquals(PdfCacheAdmission.ADMITTED, cache.put(guardSnapshot, emptySet()))

        assertEquals(
            PdfCacheAdmission.ADMITTED,
            cache.put(incoming, protectedKeys = emptySet(), guardKeys = setOf(guardSnapshot.key)),
        )

        assertSame(retained, cache.get(retained.key))
        assertNull(cache.get(guardSnapshot.key))
        assertTrue(guardSnapshot.bitmap.isRecycled)
        assertSame(incoming, cache.get(incoming.key))
        cache.clear()
    }

    @Test
    fun visibleProtectedEntryIsNeverSelectedAsVictim() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfHighTileCache(bitmapBytes(4), guard)
        val visible = snapshot(highKey(0))
        val incoming = snapshot(highKey(1))
        cache.put(visible, emptySet())

        val result = cache.put(incoming, protectedKeys = setOf(visible.key))

        assertEquals(PdfCacheAdmission.PROTECTED_NO_SPACE, result)
        assertSame(visible, cache.get(visible.key))
        assertFalse(visible.bitmap.isRecycled)
        assertEquals(1L, cache.protectedEvictionAttemptCount())
        incoming.bitmap.recycle()
        cache.clear()
    }

    @Test
    fun trimRemovesEntryNowButDefersRecycleUntilDrawPassEnds() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfBaseCache(bitmapBytes(4), guard)
        val snapshot = PdfBitmapSnapshot(PdfBaseKey(identity, revision), bitmap())
        cache.put(snapshot, emptySet())
        val drawPass = guard.acquireDrawPass()

        cache.trimToBytes(0L, emptySet())

        assertNull(cache.get(snapshot.key))
        assertFalse(snapshot.bitmap.isRecycled)
        drawPass.close()
        assertTrue(snapshot.bitmap.isRecycled)
    }

    @Test
    fun sourceRevisionInvalidationRemovesOnlyOldRevision() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfHighTileCache(bitmapBytes(4) * 2L, guard)
        val old = snapshot(highKey(0))
        val newRevision = revision.copy(fileLength = 11L)
        val fresh = snapshot(highKey(1).copy(sourceRevision = newRevision))
        cache.put(old, emptySet())
        cache.put(fresh, emptySet())

        cache.invalidate { it.sourceRevision == revision }

        assertNull(cache.get(old.key))
        assertTrue(old.bitmap.isRecycled)
        assertSame(fresh, cache.get(fresh.key))
        cache.clear()
    }

    @Test
    fun rasterRequestFactoriesUseFixedBaseAndPageAnchoredTileGeometry() {
        val source = File(identity.sourcePath)
        val base = PdfRasterRequest.base(
            key = PdfBaseKey(identity, revision),
            sourceFile = source,
            pageWidthPoints = 612f,
            pageHeightPoints = 792f,
        )
        val edge = PdfRasterRequest.highTile(
            key = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 1, 1),
            sourceFile = source,
            pageRect = PdfPageTileRect(0f, 0f, 612f, 792f),
        )

        assertEquals(459, base.widthPx)
        assertEquals(594, base.heightPx)
        assertEquals(PDF_BASE_RASTER_SCALE, base.renderScale)
        assertEquals(100, edge.widthPx)
        assertEquals(280, edge.heightPx)
        assertEquals(-512f, edge.offsetX)
        assertEquals(-512f, edge.offsetY)
    }

    @Test
    fun aliasesAndSameBitmapReplacementCountOnceAndRecycleOnlyAfterLastCacheReference() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfHighTileCache(64, guard)
        val otherCache = PdfHighTileCache(64, guard)
        val original = snapshot(highKey(0))
        cache.put(original, emptySet())
        cache.put(original.copy(key = highKey(1)), emptySet())
        cache.put(original, emptySet())
        otherCache.put(original, emptySet())
        assertEquals(64L, cache.residentBytes())
        assertEquals(64L, guard.residentByteCount())
        cache.invalidate { it == highKey(0) }
        assertFalse(original.bitmap.isRecycled)
        assertEquals(64L, cache.residentBytes())
        cache.clear()
        assertFalse(original.bitmap.isRecycled)
        otherCache.clear()
        assertTrue(original.bitmap.isRecycled)
        assertEquals(0L, cache.residentBytes())
    }

    @Test
    fun partialEvictionBeforeProtectedRejectionStillRetiresEveryVictim() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfHighTileCache(128, guard)
        val first = snapshot(highKey(0))
        val protected = snapshot(highKey(1))
        val incoming = PdfBitmapSnapshot(highKey(2), Bitmap.createBitmap(6, 4, Bitmap.Config.ARGB_8888))
        cache.put(first, emptySet())
        cache.put(protected, emptySet())
        val pass = guard.acquireDrawPass()
        assertEquals(PdfCacheAdmission.PROTECTED_NO_SPACE, cache.put(incoming, setOf(protected.key)))
        assertEquals(64L, cache.residentBytes())
        assertEquals(64L, guard.retiredByteCount())
        assertFalse(first.bitmap.isRecycled)
        pass.close()
        assertTrue(first.bitmap.isRecycled)
        assertFalse(incoming.bitmap.isRecycled)
        guard.retire(incoming.bitmap)
        cache.clear()
    }

    @Test
    fun retiringOutputIsRejectedBeforeAnyIndexOrVictimChange() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfHighTileCache(64, guard)
        val resident = snapshot(highKey(0))
        cache.put(resident, emptySet())
        val incoming = snapshot(highKey(1))
        val pass = guard.acquireDrawPass()
        guard.retire(incoming.bitmap)

        assertEquals(PdfCacheAdmission.TOO_LARGE, cache.put(incoming, emptySet()))

        assertEquals(64L, cache.residentBytes())
        assertFalse(resident.bitmap.isRecycled)
        pass.close()
        assertTrue(incoming.bitmap.isRecycled)
        cache.clear()
    }

    @Test
    fun demandFactoryKeepsEachSharedKeyOnceInItsHighestPriorityCategory() {
        val source = File(identity.sourcePath)
        val base = PdfBaseKey(identity, revision)
        val demand = PdfTileDemand.of(
            revision = 3L,
            visibleBase = listOf(request(base, source), request(base, source)),
            visibleHigh = listOf(request(highKey(0), source), request(highKey(0), source)),
            guardHigh = listOf(request(highKey(0), source), request(highKey(1), source)),
            nearPageBase = listOf(request(base, source)),
        )

        assertEquals(listOf<PdfRasterKey>(base), demand.visibleBase.map { it.key })
        assertEquals(listOf<PdfRasterKey>(highKey(0)), demand.visibleHigh.map { it.key })
        assertEquals(listOf<PdfRasterKey>(highKey(1)), demand.guardHigh.map { it.key })
        assertTrue(demand.nearPageBase.isEmpty())
    }

    @Test
    fun demandFactoryReportsSharedKeyWithConflictingGeometryAndKeepsTheFirstClaim() {
        val source = File(identity.sourcePath)
        val first = request(highKey(0), source)
        val taller = first.copy(heightPx = 8)
        val conflicts = mutableListOf<Pair<PdfRasterRequest, PdfRasterRequest>>()

        val demand = PdfTileDemand.of(
            revision = 1L,
            visibleHigh = listOf(first, taller, first),
            onGeometryConflict = { claimed, rejected -> conflicts += claimed to rejected },
        )

        assertEquals(listOf(first), demand.visibleHigh)
        assertEquals("identical repeats are not conflicts", listOf(first to taller), conflicts)
    }

    private fun highKey(x: Int) = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), x, 0)

    private fun request(key: PdfRasterKey, source: File) = PdfRasterRequest(
        key = key,
        sourceFile = source,
        widthPx = 4,
        heightPx = 4,
        renderScale = 1f,
    )

    private fun snapshot(key: PdfHighTileKey) = PdfBitmapSnapshot(key, bitmap())
    private fun bitmap(): Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    private fun bitmapBytes(edge: Int): Long = edge.toLong() * edge * 4L
}
