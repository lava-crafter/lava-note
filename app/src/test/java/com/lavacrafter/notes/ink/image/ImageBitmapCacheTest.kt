package com.lavacrafter.notes.ink.image

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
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

        assertSame(high, cache.bestFor(source, ImageRasterBucket(128)))
    }

    @Test
    fun lowerRasterRemainsSelectableAsFallback() {
        val cache = ImageBitmapCache(1_000_000L)
        val low = snapshot(128)
        assertTrue(cache.put(low))

        assertSame(low, cache.bestFor(source, ImageRasterBucket(256)))
    }

    @Test
    fun fullSourceRasterSatisfiesLargerRequest() {
        val cache = ImageBitmapCache(1_000_000L)
        val full = snapshot(128, fullSource = true)
        assertTrue(cache.put(full))

        assertSame(full, cache.bestFor(source, ImageRasterBucket(1_024)))
    }

    @Test
    fun byteBudgetEvictsLeastRecentlyUsedEntry() {
        val cache = ImageBitmapCache(32L * 32L * 4L * 2L)
        val first = snapshot(32, path = "images/first.png")
        val second = snapshot(32, path = "images/second.png")
        val third = snapshot(32, path = "images/third.png")
        assertTrue(cache.put(first))
        assertTrue(cache.put(second))
        cache.bestFor(first.key.sourceKey, first.key.bucket)
        assertTrue(cache.put(third))

        assertSame(first, cache.bestFor(first.key.sourceKey, first.key.bucket))
        assertNull(cache.bestFor(second.key.sourceKey, second.key.bucket))
        assertEquals(2, cache.entryCount())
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
}
