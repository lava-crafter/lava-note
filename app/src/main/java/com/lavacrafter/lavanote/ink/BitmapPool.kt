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
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.canvas.ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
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
    private val experimentLogsEnabled = BuildConfig.DEBUG || ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS

    fun currentSizeBytes(): Int = synchronized(lock) { currentSizeBytes }

    fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap {
        val key = BitmapPoolKey(width, height, config)

        synchronized(lock) {
            val pool = pools[key]
            while (pool != null && pool.isNotEmpty()) {
                val bitmap = pool.removeLast()
                val bitmapSize = bitmapByteSize(bitmap)
                currentSizeBytes = (currentSizeBytes - bitmapSize).coerceAtLeast(0)
                if (!bitmap.isRecycled && bitmap.width == width && bitmap.height == height && bitmap.config == config) {
                    bitmap.eraseColor(Color.TRANSPARENT)
                    logPool {
                        "historyBitmapPool.obtain: result=reuse request=${bitmapKeySummary(key)} bitmap=${bitmapSummary(bitmap)} poolBytes=$currentSizeBytes maxBytes=$maxSizeBytes"
                    }
                    return bitmap
                }
                if (!bitmap.isRecycled) {
                    logPool {
                        "historyBitmapPool.obtain: result=discardAndRecycle request=${bitmapKeySummary(key)} bitmap=${bitmapSummary(bitmap)} poolBytes=$currentSizeBytes maxBytes=$maxSizeBytes"
                    }
                    bitmap.recycle()
                } else {
                    logPool {
                        "historyBitmapPool.obtain: result=discardRecycled request=${bitmapKeySummary(key)} bitmap=${bitmapSummary(bitmap)} poolBytes=$currentSizeBytes maxBytes=$maxSizeBytes"
                    }
                }
            }
            if (pool != null && pool.isEmpty()) {
                pools.remove(key)
            }
        }

        return Bitmap.createBitmap(width, height, config).also {
            it.eraseColor(Color.TRANSPARENT)
            logPool {
                "historyBitmapPool.obtain: result=new request=${bitmapKeySummary(key)} bitmap=${bitmapSummary(it)} poolBytes=${currentSizeBytes()} maxBytes=$maxSizeBytes"
            }
        }
    }

    fun recycle(bitmap: Bitmap) {
        if (bitmap.isRecycled || !bitmap.isMutable) {
            logPool {
                "historyBitmapPool.recycle: action=drop bitmap=${bitmapSummary(bitmap)} reason=${if (bitmap.isRecycled) "alreadyRecycled" else "immutable"}"
            }
            return
        }
        val config = bitmap.config ?: Bitmap.Config.ARGB_8888
        val size = bitmapByteSize(bitmap)
        val key = BitmapPoolKey(bitmap.width, bitmap.height, config)

        synchronized(lock) {
            if (currentSizeBytes + size > maxSizeBytes) {
                logPool {
                    "historyBitmapPool.recycle: action=directRecycle request=${bitmapKeySummary(key)} bitmap=${bitmapSummary(bitmap)} reason=poolFull poolBytes=$currentSizeBytes nextSize=${currentSizeBytes + size} maxBytes=$maxSizeBytes"
                }
                bitmap.recycle()
                return
            }
            pools.getOrPut(key) { ArrayDeque() }.addLast(bitmap)
            currentSizeBytes += size
            logPool {
                "historyBitmapPool.recycle: action=pool request=${bitmapKeySummary(key)} bitmap=${bitmapSummary(bitmap)} poolBytes=$currentSizeBytes maxBytes=$maxSizeBytes"
            }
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

            logPool {
                "historyBitmapPool.trim: action=start targetBytes=$normalizedTarget poolBytes=$currentSizeBytes maxBytes=$maxSizeBytes"
            }

            while (currentSizeBytes > normalizedTarget) {
                val entry = pools.entries
                    .filter { it.value.isNotEmpty() }
                    .maxByOrNull { (_, bitmaps) -> bitmapByteSize(bitmaps.last()) }
                    ?: break
                val bitmap = entry.value.removeFirst()
                currentSizeBytes = (currentSizeBytes - bitmapByteSize(bitmap)).coerceAtLeast(0)
                if (!bitmap.isRecycled) {
                    logPool {
                        "historyBitmapPool.recycle: action=directRecycle request=${bitmapKeySummary(entry.key)} bitmap=${bitmapSummary(bitmap)} reason=trim poolBytes=$currentSizeBytes targetBytes=$normalizedTarget"
                    }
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
            logPool {
                "historyBitmapPool.clear: action=start poolBytes=$currentSizeBytes maxBytes=$maxSizeBytes bucketCount=${pools.size}"
            }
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

    private fun logPool(message: () -> String) {
        if (experimentLogsEnabled) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, message())
        }
    }

    private fun bitmapSummary(bitmap: Bitmap): String {
        val allocationBytes = runCatching { bitmap.allocationByteCount }.getOrDefault(-1)
        return "bmp#${System.identityHashCode(bitmap)} ${bitmap.width}x${bitmap.height}/${bitmap.config ?: "null"} alloc=$allocationBytes recycled=${bitmap.isRecycled}"
    }

    private fun bitmapKeySummary(key: BitmapPoolKey): String {
        return "${key.width}x${key.height}/${key.config}"
    }
}
