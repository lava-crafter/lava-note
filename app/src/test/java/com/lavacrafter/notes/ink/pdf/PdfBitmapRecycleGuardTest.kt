// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfBitmapRecycleGuardTest {
    @Test
    fun retiredBitmapIsKeptAliveUntilDrawPassCloses() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val drawPass = guard.acquireDrawPass()

        guard.retire(bitmap)

        assertFalse(bitmap.isRecycled)
        drawPass.close()
        assertTrue(bitmap.isRecycled)
    }

    @Test
    fun nestedDrawPassesDelayRecycleUntilLastPassCloses() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val first = guard.acquireDrawPass()
        val second = guard.acquireDrawPass()

        guard.retire(bitmap)
        first.close()

        assertFalse(bitmap.isRecycled)
        second.close()
        assertTrue(bitmap.isRecycled)
    }

    @Test
    fun closingDrawPassTwiceIsSafe() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val drawPass = guard.acquireDrawPass()

        guard.retire(bitmap)
        drawPass.close()
        drawPass.close()

        assertTrue(bitmap.isRecycled)
    }

    @Test
    fun duplicateRetirementIsDeduplicatedAndStillWaitsForDrawPass() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val drawPass = guard.acquireDrawPass()

        guard.retire(bitmap)
        guard.retire(bitmap)

        assertFalse(bitmap.isRecycled)
        assertTrue(guard.retiredByteCount() == bitmap.allocationByteCount.toLong())
        drawPass.close()
        assertTrue(bitmap.isRecycled)
    }

    @Test
    fun unadmittedOutputReturnsItsChargeWithoutWaitingForDrawPass() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        var released = false
        guard.onRecycled(bitmap) { released = true }
        assertTrue(guard.tryRetain(bitmap))
        guard.dropAdmissionReference(bitmap) // Failed admission: never indexed, never drawable.
        val drawPass = guard.acquireDrawPass()

        guard.retireUnadmitted(bitmap)

        assertTrue(bitmap.isRecycled)
        assertTrue(released)
        drawPass.close()
    }

    @Test
    fun unadmittedRetirementOfAPublishedAliasStillWaitsForDrawPass() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        assertTrue(guard.tryRetain(bitmap))
        assertTrue(guard.tryRetain(bitmap))
        guard.dropAdmissionReference(bitmap) // The first reference was admitted and may be drawn.
        val drawPass = guard.acquireDrawPass()
        guard.release(bitmap)

        guard.retireUnadmitted(bitmap)

        assertFalse(bitmap.isRecycled)
        drawPass.close()
        assertTrue(bitmap.isRecycled)
    }

    @Test
    fun retiringOrRecycledBitmapCannotBeRetainedForAdmission() {
        val guard = PdfBitmapRecycleGuard()
        val retiring = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val recycled = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).also { it.recycle() }
        val drawPass = guard.acquireDrawPass()
        guard.retire(retiring)

        assertFalse(guard.tryRetain(retiring))
        assertFalse(guard.tryRetain(recycled))
        drawPass.close()
        assertTrue(retiring.isRecycled)
    }

    @Test
    fun duplicateImmediateRetirementRecyclesOnlyOnceWithoutFailure() {
        val guard = PdfBitmapRecycleGuard()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

        guard.retire(bitmap)
        guard.retire(bitmap)

        assertTrue(bitmap.isRecycled)
        assertTrue(guard.retiredByteCount() == 0L)
    }
}
