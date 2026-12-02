// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.manager

import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import org.junit.Assert.*
import org.junit.Test

class RebuildBrushMemoTest {
    private val brush = Brush(color = 0xff204020.toInt(), size = 2f)

    @Test fun equalImmutableParametersShareOnlyWithinLoadScope() {
        val memo = RebuildBrushMemo<Any>()
        var calls = 0
        val first = memo.getOrCreate(brush) { calls++; Any() }
        repeat(10_000) { assertSame(first, memo.getOrCreate(brush.copy()) { calls++; Any() }) }
        assertEquals(1, calls)
        memo.clear()
        assertNotSame(first, memo.getOrCreate(brush) { calls++; Any() })
        assertEquals(2, calls)
    }
    @Test fun allBrushValueChangesRemainSeparateIncludingFamilyAndPrecision() {
        val memo = RebuildBrushMemo<Any>()
        val first = memo.getOrCreate(brush) { Any() }
        for (changed in listOf(brush.copy(color = 1), brush.copy(size = 3f),
            brush.copy(epsilon = .02f), brush.copy(alpha = .5f), brush.copy(penMode = PenMode.FOUNTAIN_PEN))) {
            assertNotSame(first, memo.getOrCreate(changed) { Any() })
        }
    }
    @Test fun boundedFifoEvictsReferencesWithoutChangingAlreadyReturnedValue() {
        val memo = RebuildBrushMemo<Any>(capacity = 2)
        val first = memo.getOrCreate(brush) { Any() }
        val second = memo.getOrCreate(brush.copy(color = 2)) { Any() }
        memo.getOrCreate(brush.copy(color = 3)) { Any() }
        assertSame(second, memo.getOrCreate(brush.copy(color = 2)) { Any() })
        assertNotSame(first, memo.getOrCreate(brush) { Any() })
    }
    @Test fun failedConstructionDoesNotEvictOrMemoizeFailure() {
        val memo = RebuildBrushMemo<Any>(capacity = 1)
        val first = memo.getOrCreate(brush) { Any() }
        assertThrows(IllegalArgumentException::class.java) {
            memo.getOrCreate(brush.copy(color = 2)) { throw IllegalArgumentException("SDK rejects brush") }
        }
        assertSame(first, memo.getOrCreate(brush) { Any() })
        assertNotNull(memo.getOrCreate(brush.copy(color = 2)) { Any() })
    }
}
