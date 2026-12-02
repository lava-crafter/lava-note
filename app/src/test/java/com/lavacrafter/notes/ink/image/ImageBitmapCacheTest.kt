// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.image

import android.graphics.Bitmap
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
class ImageBitmapCacheTest {
    private val source = ImageSourceKey.of(1L, "./images/photo.png")

    @Test
    fun adequateHigherRasterSatisfiesLowerRequest() {
        val cache = ImageBitmapCache(1_000_000L)
        val high = snapshot(256)
        assertTrue(cache.put(high))

        assertSame(high, cachedSnapshot(cache, source, ImageRasterBucket(128)))
    }

    @Test
    fun lowerRasterRemainsSelectableAsFallback() {
        val cache = ImageBitmapCache(1_000_000L)
        val low = snapshot(128)
        assertTrue(cache.put(low))

        assertSame(low, cachedSnapshot(cache, source, ImageRasterBucket(256)))
    }

    @Test
    fun fullSourceRasterSatisfiesLargerRequest() {
        val cache = ImageBitmapCache(1_000_000L)
        val full = snapshot(128, fullSource = true)
        assertTrue(cache.put(full))

        assertSame(full, cachedSnapshot(cache, source, ImageRasterBucket(1_024)))
    }

    @Test
    fun byteBudgetEvictsLeastRecentlyUsedEntry() {
        val cache = ImageBitmapCache(32L * 32L * 4L * 2L)
        val first = snapshot(32, path = "images/first.png")
        val second = snapshot(32, path = "images/second.png")
        val third = snapshot(32, path = "images/third.png")
        assertTrue(cache.put(first))
        assertTrue(cache.put(second))
        cachedSnapshot(cache, first.key.sourceKey, first.key.bucket)
        assertTrue(cache.put(third))

        assertSame(first, cachedSnapshot(cache, first.key.sourceKey, first.key.bucket))
        assertNull(cachedSnapshot(cache, second.key.sourceKey, second.key.bucket))
        assertEquals(2, cache.entryCount())
    }

    @Test
    fun evictionRecyclesBitmapOnlyAfterActiveDrawLeaseCloses() {
        val cache = ImageBitmapCache(32L * 32L * 4L)
        val first = snapshot(32, path = "images/first.png")
        val second = snapshot(32, path = "images/second.png")
        assertTrue(cache.put(first))
        val lease = requireNotNull(cache.acquireBest(first.key.sourceKey, first.key.bucket))

        assertTrue(cache.put(second))
        assertFalse(first.bitmap.isRecycled)

        lease.close()
        assertTrue(first.bitmap.isRecycled)
    }

    @Test
    fun admissionMayDropRedundantLargeRasterButKeepsOneRasterPerVisibleSource() {
        val high = snapshot(32, path = "images/visible.png")
        val low = snapshot(24, path = "images/visible.png")
        val entering = snapshot(32, path = "images/entering.png")
        val cache = ImageBitmapCache(high.allocationBytes + low.allocationBytes)
        assertTrue(cache.put(high))
        assertTrue(cache.put(low, maximumReusableBytes = 0L))

        assertTrue(cache.put(entering, protectedSourceKeys = setOf(high.key.sourceKey)))

        assertTrue(high.bitmap.isRecycled)
        assertSame(low, cachedSnapshot(cache, low.key.sourceKey, low.key.bucket))
        assertSame(entering, cachedSnapshot(cache, entering.key.sourceKey, entering.key.bucket))
    }

    @Test
    fun lowMemoryStyleTrimDropsOffscreenRasterWithoutDroppingLastVisibleRaster() {
        val visible = snapshot(32, path = "images/visible.png")
        val offscreen = snapshot(32, path = "images/offscreen.png")
        val cache = ImageBitmapCache(visible.allocationBytes + offscreen.allocationBytes)
        assertTrue(cache.put(visible))
        assertTrue(cache.put(offscreen))

        cache.trimToBytes(
            targetBytes = 0L,
            protectedSourceKeys = setOf(visible.key.sourceKey),
            evictProtectedWhenRequired = false,
        )

        assertSame(visible, cachedSnapshot(cache, visible.key.sourceKey, visible.key.bucket))
        assertFalse(visible.bitmap.isRecycled)
        assertTrue(offscreen.bitmap.isRecycled)
    }

    private fun snapshot(
        size: Int,
        path: String = "images/photo.png",
        fullSource: Boolean = false,
    ): ImageBitmapSnapshot {
        val key = ImageRasterKey(ImageSourceKey.of(1L, path), ImageRasterBucket(size))
        return ImageBitmapSnapshot(
            key = key,
            bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888),
            sourceWidthPx = size,
            sourceHeightPx = size,
            isFullSource = fullSource,
        )
    }

    private fun cachedSnapshot(
        cache: ImageBitmapCache,
        sourceKey: ImageSourceKey,
        bucket: ImageRasterBucket,
    ): ImageBitmapSnapshot? = cache.acquireBest(sourceKey, bucket)?.use { it.snapshot }
}
