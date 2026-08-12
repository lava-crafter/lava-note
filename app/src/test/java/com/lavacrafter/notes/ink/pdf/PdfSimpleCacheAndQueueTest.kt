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
class PdfSimpleCacheAndQueueTest {
    private val identity = PdfPageIdentity(7L, "/tmp/simple.pdf", 0)
    private val revision = PdfSourceRevision("/tmp/simple.pdf", 10L, 20L)

    @Test
    fun demandDifferenceDoesNotLetCacheHitsStarveLaterMissingKey() {
        val keys = (0..100).map { highKey(it) }

        val missing = PdfSimpleDemandScheduler.missing(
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

        repeat(100) { queue.offer(guard, PdfSimpleRasterPriority.GUARD_HIGH, demandRevision = 1L) }
        queue.offer(guard, PdfSimpleRasterPriority.VISIBLE_HIGH, demandRevision = 2L)
        queue.offer(visible, PdfSimpleRasterPriority.VISIBLE_HIGH, demandRevision = 1L)

        assertEquals(2, queue.size())
        assertEquals(guard.key, queue.poll()?.key)
        assertEquals(visible.key, queue.poll()?.key)
        assertNull(queue.poll())
    }

    @Test
    fun highCacheEvictsGuardBeforeOlderNonGuard() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfHighTileCache(bitmapBytes(4) * 2L, guard)
        val retained = snapshot(highKey(0))
        val guardSnapshot = snapshot(highKey(1))
        val incoming = snapshot(highKey(2))
        assertEquals(PdfSimpleCacheAdmission.ADMITTED, cache.put(retained, emptySet()))
        assertEquals(PdfSimpleCacheAdmission.ADMITTED, cache.put(guardSnapshot, emptySet()))

        assertEquals(
            PdfSimpleCacheAdmission.ADMITTED,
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

        assertEquals(PdfSimpleCacheAdmission.PROTECTED_NO_SPACE, result)
        assertSame(visible, cache.get(visible.key))
        assertFalse(visible.bitmap.isRecycled)
        assertEquals(0L, cache.protectedEvictionAttemptCount())
        incoming.bitmap.recycle()
        cache.clear()
    }

    @Test
    fun trimRemovesEntryNowButDefersRecycleUntilDrawPassEnds() {
        val guard = PdfBitmapRecycleGuard()
        val cache = PdfBaseCache(bitmapBytes(4), guard)
        val snapshot = PdfSimpleBitmapSnapshot(PdfBaseKey(identity, revision), bitmap())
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
        val base = PdfSimpleRasterRequest.base(
            key = PdfBaseKey(identity, revision),
            sourceFile = source,
            pageWidthPoints = 612f,
            pageHeightPoints = 792f,
        )
        val edge = PdfSimpleRasterRequest.highTile(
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

    private fun highKey(x: Int) = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), x, 0)

    private fun request(key: PdfRasterKey, source: File) = PdfSimpleRasterRequest(
        key = key,
        sourceFile = source,
        widthPx = 4,
        heightPx = 4,
        renderScale = 1f,
    )

    private fun snapshot(key: PdfHighTileKey) = PdfSimpleBitmapSnapshot(key, bitmap())
    private fun bitmap(): Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    private fun bitmapBytes(edge: Int): Long = edge.toLong() * edge * 4L
}
