package com.lavacrafter.notes.ink
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import android.graphics.Bitmap
import android.graphics.Color
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class BitmapPool(private val maxSizeBytes: Int) {
    private val currentSizeBytes = AtomicInteger(0)
    private val pools = ConcurrentHashMap<Int, MutableList<Bitmap>>()

    fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap {
        val key = width xor (height shl 16) // Simple key for size matching

        synchronized(pools) {
            val pool = pools[key]
            if (pool != null && pool.isNotEmpty()) {
                val bitmap = pool.removeAt(pool.size - 1)
                if (bitmap.width == width && bitmap.height == height && bitmap.config == config) {
                    currentSizeBytes.addAndGet(-bitmap.byteSize())
                    bitmap.eraseColor(Color.TRANSPARENT)
                    return bitmap
                }
                // If mismatch, recycle it and decrease current size
                currentSizeBytes.addAndGet(-bitmap.byteSize())
                bitmap.recycle()
            }
        }

        return Bitmap.createBitmap(width, height, config).also { it.eraseColor(Color.TRANSPARENT) }
    }

    fun recycle(bitmap: Bitmap) {
        val width = bitmap.width
        val height = bitmap.height
        val size = bitmap.byteSize()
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

    private fun Bitmap.byteSize(): Int {
        return runCatching { allocationByteCount }.getOrDefault(width * height * 4)
    }
}
