// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import java.nio.ByteBuffer

/** Health-only native allocation diagnostic; not a production allocator count or product workload. */
class ProfileNativeAllocationHealth private constructor(
    val bitmaps: List<Bitmap>,
    val directBuffer: ByteBuffer,
) {
    fun metadata(): Map<String, Any> = mapOf(
        "diagnosticOnly" to true,
        "acceptanceEligible" to false,
        "expectedBitmapBytes" to bitmaps.sumOf { it.allocationByteCount },
        "expectedDirectCapacityBytes" to directBuffer.capacity(),
        "bitmapCount" to bitmaps.size,
    )

    companion object {
        private const val BITMAP_SIZE = 2048
        private const val DIRECT_BUFFER_BYTES = 8 * 1024 * 1024

        fun allocate(): ProfileNativeAllocationHealth {
            val bitmaps = mutableListOf<Bitmap>()
            try {
                for (color in listOf(0xff123456.toInt(), 0xffabcdef.toInt())) {
                    val bitmap = Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
                    bitmaps += bitmap
                    bitmap.eraseColor(color)
                }
                val buffer = ByteBuffer.allocateDirect(DIRECT_BUFFER_BYTES)
                for (offset in 0 until buffer.capacity() step 4096) {
                    buffer.put(offset, (offset / 4096).toByte())
                }
                return ProfileNativeAllocationHealth(bitmaps.toList(), buffer)
            } catch (failure: Throwable) {
                bitmaps.forEach { it.recycle() }
                throw failure
            }
        }
    }
}
