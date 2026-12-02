// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import com.lavacrafter.notes.ink.history.HistoryBitmapRecycleGuard
import com.lavacrafter.notes.ink.pdf.PdfBitmapRecycleGuard
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RenderBitmapLifetimeTest {
    @Test
    fun independentPhysicalCountsMatchLeasesThroughAliasRetirementAndClose() {
        listOf(PdfBitmapRecycleGuard(), HistoryBitmapRecycleGuard()).forEach { guard ->
            val allocator = RenderMemoryAllocator(128L)
            val consumer = allocator.registerConsumer("owner")
            val bitmaps = mutableListOf<Bitmap>()
            var allocations = 0
            var recycles = 0
            fun allocate(): Pair<Bitmap, RenderMemoryAllocator.Lease> {
                val lease = (consumer.reserve(request(64L)) as RenderMemoryAllocator.Reservation.Granted).lease
                val bitmap = RenderBitmapAllocation.create(4, 4)
                allocations++
                bitmaps += bitmap
                guard.bindLease(bitmap, consumer, lease)
                guard.onRecycled(bitmap) { assertTrue(bitmap.isRecycled); recycles++ }
                return bitmap to lease
            }
            val (resident, lease) = allocate()
            consumer.transfer(lease, RenderMemoryAllocator.Residency.RESIDENT)
            guard.retain(resident)
            guard.retain(resident) // Second cache key, not a second physical allocation.
            val (scratch, _) = allocate()
            val firstPass = guard.acquireDrawPass()
            val secondPass = guard.acquireDrawPass()
            guard.release(resident)
            assertEquals(0L, guard.retiredByteCount())
            assertEquals(64L, guard.residentByteCount())
            guard.release(resident)
            guard.retire(resident) // Duplicate retirement must not duplicate accounting/callbacks.
            guard.retire(scratch)
            assertEquals(0L, guard.residentByteCount())
            consumer.close()
            assertEquals(128L, bitmaps.filterNot { it.isRecycled }.sumOf { it.allocationByteCount.toLong() })
            assertEquals(128L, allocator.snapshot().grantedBytes)
            assertEquals(128L, guard.retiredByteCount())
            assertEquals(128L, allocator.snapshot().retiredBytes)
            assertEquals(0L, allocator.snapshot().transientBytes)
            assertEquals(0L, allocator.snapshot().residentBytes)
            assertEquals(0, recycles)
            val other = allocator.registerConsumer("other")
            assertTrue(other.reserve(request(1L).copy(ownerId = "other")) is RenderMemoryAllocator.Reservation.Denied)
            firstPass.close()
            assertEquals(128L, allocator.snapshot().grantedBytes)
            secondPass.close()
            secondPass.close()
            assertEquals(allocations, recycles)
            assertTrue(bitmaps.all { it.isRecycled })
            assertEquals(0L, allocator.snapshot().grantedBytes)
            assertEquals(0, allocator.snapshot().leaseCount)
        }
    }

    @Test
    fun bindingAnAliasReturnsRedundantReservationWithoutDoubleChargeOrRelease() {
        val allocator = RenderMemoryAllocator(128)
        val consumer = allocator.registerConsumer("owner")
        val guard = PdfBitmapRecycleGuard()
        val bitmap = RenderBitmapAllocation.create(4, 4)
        val first = (consumer.reserve(request(64)) as RenderMemoryAllocator.Reservation.Granted).lease
        val second = (consumer.reserve(request(64)) as RenderMemoryAllocator.Reservation.Granted).lease
        assertSame(first, guard.bindLease(bitmap, consumer, first))
        assertSame(first, guard.bindLease(bitmap, consumer, second))
        assertEquals(64L, allocator.snapshot().grantedBytes)
        guard.retire(bitmap)
        guard.retire(bitmap)
        assertEquals(0L, allocator.snapshot().grantedBytes)
        assertEquals(0, allocator.snapshot().leaseCount)
    }

    @Test
    fun freshSoftwareAllocationBoundIncludesOddWidthRowsAndRejectsOverflowBeforeAllocation() {
        listOf(1 to 1, 3 to 7, 513 to 11, 512 to 512).forEach { (width, height) ->
            val bitmap = RenderBitmapAllocation.create(width, height)
            assertTrue(bitmap.allocationByteCount <= RenderBitmapAllocation.upperBoundBytes(width, height))
            bitmap.recycle()
        }
        assertThrows(IllegalArgumentException::class.java) { RenderBitmapAllocation.upperBoundBytes(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { RenderBitmapAllocation.upperBoundBytes(Int.MAX_VALUE, Int.MAX_VALUE) }
    }

    private fun request(bytes: Long) = RenderMemoryAllocator.Request(
        ownerId = "owner", paneId = "pane", documentId = "document",
        resourceKind = RenderMemoryAllocator.ResourceKind.SCRATCH,
        priority = RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
        bucket = null, demandRevision = 1, bytes = bytes, tag = "output",
    )
}
