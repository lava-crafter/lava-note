// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileNativeAllocationHealthTest {
    @Test fun allocatesAndRetainsExpectedNativeBuffersAsHealthOnly() {
        val health = ProfileNativeAllocationHealth.allocate()
        assertEquals(2, health.bitmaps.size)
        assertTrue(health.bitmaps.all { it.config == Bitmap.Config.ARGB_8888 && !it.isRecycled })
        assertEquals(listOf(0xff123456.toInt(), 0xffabcdef.toInt()), health.bitmaps.map { it.getPixel(0, 0) })
        assertEquals(2 * 2048 * 2048 * 4, health.bitmaps.sumOf { it.allocationByteCount })
        assertTrue(health.directBuffer.isDirect)
        assertEquals(8 * 1024 * 1024, health.directBuffer.capacity())
        assertEquals(0, health.directBuffer.get(0).toInt())
        assertEquals(1, health.directBuffer.get(4096).toInt())
        assertEquals(2047.toByte().toInt(), health.directBuffer.get(4096 * 2047).toInt())

        val metadata = health.metadata()
        assertEquals(true, metadata["diagnosticOnly"])
        assertEquals(false, metadata["acceptanceEligible"])
        assertEquals(2, metadata["bitmapCount"])
        assertEquals(2 * 2048 * 2048 * 4, metadata["expectedBitmapBytes"])
        assertEquals(8 * 1024 * 1024, metadata["expectedDirectCapacityBytes"])
        assertFalse(health.bitmaps.any { it.isRecycled })
    }
}
