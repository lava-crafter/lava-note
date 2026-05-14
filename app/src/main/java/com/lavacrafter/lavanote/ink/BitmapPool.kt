package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Color
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class BitmapPool(private val maxSizeBytes: Int) {
    private val currentSizeBytes = AtomicInteger(0)
    private val pools = ConcurrentHashMap<Int, MutableList<Bitmap>>()

    fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap {
        val size = width * height * 4 // Assuming ARGB_8888
        val key = width xor (height shl 16) // Simple key for size matching

        synchronized(pools) {
            val pool = pools[key]
            if (pool != null && pool.isNotEmpty()) {
                val bitmap = pool.removeAt(pool.size - 1)
                if (bitmap.width == width && bitmap.height == height && bitmap.config == config) {
                    bitmap.eraseColor(Color.TRANSPARENT)
                    return bitmap
                }
                // If mismatch, recycle it and decrease current size
                bitmap.recycle()
                currentSizeBytes.addAndGet(-size)
            }
        }

        return Bitmap.createBitmap(width, height, config).also { it.eraseColor(Color.TRANSPARENT) }
    }

    fun recycle(bitmap: Bitmap) {
        val width = bitmap.width
        val height = bitmap.height
        val size = width * height * 4
        val key = width xor (height shl 16)

        synchronized(pools) {
            if (currentSizeBytes.get() + size > maxSizeBytes) {
                bitmap.recycle()
                return
            }
            pools.getOrPut(key) { mutableListOf() }.add(bitmap)
            currentSizeBytes.addAndGet(size)
        }
    }

    fun clear() {
        synchronized(pools) {
            pools.values.forEach { pool ->
                pool.forEach { it.recycle() }
            }
            pools.clear()
            currentSizeBytes.set(0)
        }
    }
}
