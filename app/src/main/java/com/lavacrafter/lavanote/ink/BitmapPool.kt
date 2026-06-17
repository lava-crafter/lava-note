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
import java.util.ArrayDeque

class BitmapPool(private val maxSizeBytes: Int) {
    private data class BitmapPoolKey(
        val width: Int,
        val height: Int,
        val config: Bitmap.Config,
    )

    private val lock = Any()
    private val pools = HashMap<BitmapPoolKey, ArrayDeque<Bitmap>>()
    private var currentSizeBytes: Int = 0

    fun currentSizeBytes(): Int = synchronized(lock) { currentSizeBytes }

    fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap {
        val key = BitmapPoolKey(width, height, config)

        synchronized(lock) {
            val pool = pools[key]
            while (pool != null && pool.isNotEmpty()) {
                val bitmap = pool.removeLast()
                currentSizeBytes = (currentSizeBytes - bitmapByteSize(bitmap)).coerceAtLeast(0)
                if (!bitmap.isRecycled && bitmap.width == width && bitmap.height == height && bitmap.config == config) {
                    bitmap.eraseColor(Color.TRANSPARENT)
                    return bitmap
                }
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
            if (pool != null && pool.isEmpty()) {
                pools.remove(key)
            }
        }

        return Bitmap.createBitmap(width, height, config).also { it.eraseColor(Color.TRANSPARENT) }
    }

    fun recycle(bitmap: Bitmap) {
        if (bitmap.isRecycled || !bitmap.isMutable) {
            return
        }
        val config = bitmap.config ?: Bitmap.Config.ARGB_8888
        val size = bitmapByteSize(bitmap)
        val key = BitmapPoolKey(bitmap.width, bitmap.height, config)

        synchronized(lock) {
            if (currentSizeBytes + size > maxSizeBytes) {
                bitmap.recycle()
                return
            }
            pools.getOrPut(key) { ArrayDeque() }.addLast(bitmap)
            currentSizeBytes += size
        }
    }

    fun trimToHalf() {
        trimToSize(maxSizeBytes / 2)
    }

    fun trimToSize(targetBytes: Int) {
        val normalizedTarget = targetBytes.coerceAtLeast(0)
        synchronized(lock) {
            if (currentSizeBytes <= normalizedTarget) {
                return
            }

            while (currentSizeBytes > normalizedTarget) {
                val entry = pools.entries
                    .filter { it.value.isNotEmpty() }
                    .maxByOrNull { (_, bitmaps) -> bitmapByteSize(bitmaps.last()) }
                    ?: break
                val bitmap = entry.value.removeFirst()
                currentSizeBytes = (currentSizeBytes - bitmapByteSize(bitmap)).coerceAtLeast(0)
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
                if (entry.value.isEmpty()) {
                    pools.remove(entry.key)
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            pools.values.forEach { pool ->
                pool.forEach { it.recycle() }
            }
            pools.clear()
            currentSizeBytes = 0
        }
    }

    private fun bitmapByteSize(bitmap: Bitmap): Int {
        return bitmap.allocationByteCount
    }
}
