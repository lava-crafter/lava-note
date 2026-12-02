// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryBitmapCacheTest {
    private val content = HistoryContentIdentity(
        noteId = 1L,
        branchId = "main",
        sourceInstanceId = 1,
        contentRevision = 1L,
        hiddenStrokeIds = emptyList(),
        geometrySignature = 1,
    )
    private val guard = HistoryBitmapRecycleGuard()

    @Test
    fun protectedEntriesAreNotEvictedToAdmitAnotherBitmap() {
        val cache = HistoryBitmapCache<HistoryHighKey>(128L, guard, preferGuardVictims = true)
        val first = snapshot(key(0), bitmap())
        val second = snapshot(key(1), bitmap())
        val incoming = snapshot(key(2), bitmap())
        cache.put(first, emptySet())
        cache.put(second, emptySet())

        val admission = cache.put(incoming, setOf(first.key, second.key))

        assertEquals(HistoryCacheAdmission.PROTECTED_NO_SPACE, admission)
        assertEquals(2, cache.entryCount())
        assertEquals(1L, cache.protectedEvictionAttemptCount())
        incoming.bitmap?.recycle()
        cache.clear()
    }

    @Test
    fun highCacheEvictsGuardBeforeOlderNonGuardEntry() {
        val cache = HistoryBitmapCache<HistoryHighKey>(128L, guard, preferGuardVictims = true)
        val nonGuard = snapshot(key(0), bitmap())
        val guardEntry = snapshot(key(1), bitmap())
        cache.put(nonGuard, emptySet())
        cache.put(guardEntry, emptySet())
        cache.get(guardEntry.key)

        cache.put(snapshot(key(2), bitmap()), protectedKeys = emptySet(), guardKeys = setOf(guardEntry.key))

        assertNull(cache.get(guardEntry.key))
        assertTrue(cache.contains(nonGuard.key))
        cache.clear()
    }

    @Test
    fun evictedBitmapRecyclesOnlyAfterActiveDrawPassEnds() {
        val cache = HistoryBitmapCache<HistoryHighKey>(64L, guard, preferGuardVictims = true)
        val original = snapshot(key(0), bitmap())
        val originalBitmap = checkNotNull(original.bitmap)
        cache.put(original, emptySet())
        val drawPass = guard.acquireDrawPass()

        cache.clear()

        assertFalse(originalBitmap.isRecycled)
        assertEquals(64L, guard.retiredByteCount())
        drawPass.close()
        assertTrue(originalBitmap.isRecycled)
    }

    @Test
    fun emptyReadinessMarkersRemainEntryBounded() {
        val cache = HistoryBitmapCache<HistoryHighKey>(
            budgetBytes = 64L,
            recycleGuard = guard,
            preferGuardVictims = true,
            maxEntries = 2,
        )
        repeat(3) { x ->
            cache.put(
                HistoryBitmapSnapshot(
                    key = key(x),
                    bitmap = null,
                    renderDocumentRect = HistoryRect(0f, 0f, 4f, 4f),
                    coreDocumentRect = HistoryRect(0f, 0f, 4f, 4f),
                    coreBitmapRect = HistoryPixelRect(0, 0, 4, 4),
                    renderScale = 1f,
                    renderedStrokeIds = emptySet(),
                ),
                protectedKeys = emptySet(),
            )
        }

        assertEquals(2, cache.entryCount())
        assertEquals(1L, cache.evictionCount())
    }

    @Test
    fun rekeyTransfersBitmapOwnershipWithoutCopyOrRecycle() {
        val cache = HistoryBitmapCache<HistoryHighKey>(128L, guard, preferGuardVictims = true)
        val source = snapshot(key(0), bitmap())
        val targetContent = content.copy(contentRevision = 2L)
        val targetKey = source.key.copy(pageIdentity = source.key.pageIdentity.copy(content = targetContent))
        cache.put(source, emptySet())

        assertTrue(cache.rekey(source.key, targetKey) { it.copy(key = targetKey) })

        assertNull(cache.get(source.key))
        assertTrue(cache.get(targetKey)?.bitmap === source.bitmap)
        assertFalse(source.bitmap!!.isRecycled)
        assertEquals(64L, cache.residentBytes())
        cache.clear()
    }

    @Test
    fun aliasesAndRekeyIntoAliasedDestinationPreserveOnePhysicalCharge() {
        val cache = HistoryBitmapCache<HistoryHighKey>(64, guard, true)
        val source = snapshot(key(0), bitmap())
        cache.put(source, emptySet())
        cache.put(source.copy(key = key(1)), emptySet())
        cache.put(source, emptySet())
        assertEquals(64L, cache.residentBytes())
        assertEquals(64L, cache.residentBytes(setOf(key(0), key(1))))
        assertTrue(cache.rekey(key(0), key(1)) { it.copy(key = key(1)) })
        assertEquals(64L, cache.residentBytes())
        assertFalse(source.bitmap!!.isRecycled)
        cache.clear()
        assertTrue(source.bitmap.isRecycled)
        assertEquals(0L, cache.residentBytes())
    }

    @Test
    fun rekeyValidationOrExceptionDoesNotLoseSourceAndOccupiedDestinationRetiresSafely() {
        val cache = HistoryBitmapCache<HistoryHighKey>(128, guard, true)
        val source = snapshot(key(0), bitmap())
        val destination = snapshot(key(1), bitmap())
        cache.put(source, emptySet())
        cache.put(destination, emptySet())
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            cache.rekey(key(0), key(1)) { it.copy(key = key(1), bitmap = destination.bitmap) }
        }
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            cache.rekey(key(0), key(1)) { error("bad transform") }
        }
        assertEquals(128L, cache.residentBytes())
        assertTrue(cache.get(key(0))?.bitmap === source.bitmap)
        val pass = guard.acquireDrawPass()
        cache.rekey(key(0), key(1)) { it.copy(key = key(1)) }
        assertEquals(64L, cache.residentBytes())
        assertEquals(64L, guard.retiredByteCount())
        pass.close()
        assertTrue(destination.bitmap!!.isRecycled)
        assertFalse(source.bitmap!!.isRecycled)
        cache.clear()
    }

    @Test
    fun intersectingUsesExactPageAndCoreBoundsAndTracksRekeyEvictionAndClear() {
        val cache = HistoryBitmapCache<HistoryHighKey>(128, guard, true, maxEntries = 2)
        val page = key(0).pageIdentity
        val first = snapshot(key(0), bitmap()).copy(coreDocumentRect = HistoryRect(0f, 0f, 10f, 10f))
        val differentRegionSameTile = snapshot(
            key(0).copy(pageIdentity = page.copy(documentRect = HistoryRect(100f, 0f, 1_000f, 1_000f)), scaleBucket = HistoryScaleBucketId(2_000)),
            bitmap(),
        ).copy(coreDocumentRect = HistoryRect(100f, 0f, 110f, 10f))
        cache.put(first, emptySet())
        cache.put(differentRegionSameTile, emptySet())

        assertEquals(listOf(first), cache.intersecting(page, HistoryRect(2f, 2f, 3f, 3f)))
        assertTrue(cache.intersecting(page, HistoryRect(20f, 2f, 30f, 3f)).isEmpty())
        assertEquals(listOf(differentRegionSameTile), cache.intersecting(differentRegionSameTile.key.pageIdentity, HistoryRect(101f, 2f, 102f, 3f)))

        val movedKey = first.key.copy(pageIdentity = first.key.pageIdentity.copy(content = content.copy(contentRevision = 2L)))
        cache.rekey(first.key, movedKey) { it.copy(key = movedKey) }
        assertTrue(cache.intersecting(page, HistoryRect(2f, 2f, 3f, 3f)).isEmpty())
        assertEquals(listOf(first.copy(key = movedKey)), cache.intersecting(movedKey.pageIdentity, HistoryRect(2f, 2f, 3f, 3f)))
        cache.put(snapshot(key(1), bitmap()), emptySet())
        cache.put(snapshot(key(2), bitmap()), emptySet()) // evicts the rekeyed entry
        assertTrue(cache.intersecting(movedKey.pageIdentity, HistoryRect(2f, 2f, 3f, 3f)).isEmpty())
        cache.clear()
        assertTrue(cache.intersecting(page, HistoryRect(0f, 0f, 10f, 10f)).isEmpty())
    }

    /** Profile diagnostics read through inspect(); it must leave eviction order and hit counts as release has them. */
    @Test
    fun inspectDoesNotTouchLruOrderOrCounts() {
        val cache = HistoryBitmapCache<HistoryHighKey>(128, guard, true)
        val older = snapshot(key(0), bitmap())
        val newer = snapshot(key(1), bitmap())
        cache.put(older, emptySet())
        cache.put(newer, emptySet())
        val hits = cache.hitCount(); val misses = cache.missCount()

        assertTrue(cache.inspect(older.key) === older)
        assertNull(cache.inspect(key(9)))
        assertEquals(hits, cache.hitCount())
        assertEquals(misses, cache.missCount())

        cache.put(snapshot(key(2), bitmap()), emptySet())
        assertFalse("inspect must not refresh the least recently used entry", cache.peek(older.key))
        assertTrue(cache.peek(newer.key))
        cache.clear()
    }

    @Test
    fun partialEvictionBeforeProtectedRejectionReleasesRemovedReference() {
        val cache = HistoryBitmapCache<HistoryHighKey>(128, guard, true)
        val first = snapshot(key(0), bitmap())
        val protected = snapshot(key(1), bitmap())
        val incoming = snapshot(key(2), Bitmap.createBitmap(6, 4, Bitmap.Config.ARGB_8888))
        cache.put(first, emptySet())
        cache.put(protected, emptySet())
        assertEquals(HistoryCacheAdmission.PROTECTED_NO_SPACE, cache.put(incoming, setOf(protected.key)))
        assertEquals(64L, cache.residentBytes())
        assertTrue(first.bitmap!!.isRecycled)
        assertFalse(incoming.bitmap!!.isRecycled)
        guard.retire(incoming.bitmap)
        cache.clear()
    }

    @Test
    fun retiringOutputIsRejectedBeforeAnyIndexOrVictimChange() {
        val cache = HistoryBitmapCache<HistoryHighKey>(64, guard, true)
        val resident = snapshot(key(0), bitmap())
        cache.put(resident, emptySet())
        val incoming = snapshot(key(1), bitmap())
        val pass = guard.acquireDrawPass()
        guard.retire(incoming.bitmap!!)

        assertEquals(HistoryCacheAdmission.TOO_LARGE, cache.put(incoming, emptySet()))

        assertEquals(1, cache.entryCount())
        assertEquals(64L, cache.residentBytes())
        assertFalse(resident.bitmap!!.isRecycled)
        pass.close()
        assertTrue(incoming.bitmap.isRecycled)
        cache.clear()
    }

    private fun key(x: Int): HistoryHighKey = HistoryHighKey(
        pageIdentity = HistoryPageIdentity(content, 1L, 0, HistoryRect(0f, 0f, 1_000f, 1_000f)),
        scaleBucket = HistoryScaleBucketId(1_000),
        tileX = x,
        tileY = 0,
    )

    private fun bitmap(): Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

    private fun snapshot(key: HistoryHighKey, bitmap: Bitmap) = HistoryBitmapSnapshot(
        key = key,
        bitmap = bitmap,
        renderDocumentRect = HistoryRect(0f, 0f, 4f, 4f),
        coreDocumentRect = HistoryRect(0f, 0f, 4f, 4f),
        coreBitmapRect = HistoryPixelRect(0, 0, 4, 4),
        renderScale = 1f,
        renderedStrokeIds = emptySet(),
    )
}
