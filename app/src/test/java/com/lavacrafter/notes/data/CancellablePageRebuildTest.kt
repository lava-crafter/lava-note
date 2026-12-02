// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CancellablePageRebuildTest {
    @Test fun `preserves order and filters null rows`() {
        val result = mutableListOf<Int>()
        rebuildCancellablePageRows(listOf(3, 1, 2), result, {}, { if (it == 1) null else it })
        assertEquals(listOf(3, 2), result)
    }

    @Test fun `checks cancellation during large rebuild`() {
        var checks = 0
        var rebuilt = 0
        assertThrows(CancellationException::class.java) {
            rebuildCancellablePageRows((0 until 5000).toList(), mutableListOf<Int>(), {
                if (++checks == 3) throw CancellationException()
            }, { rebuilt++; it })
        }
        assertEquals(32, rebuilt)
    }

    @Test fun `stops at next bounded check after cancellation at row seventeen`() {
        var rebuilt = 0
        var canceled = false
        assertThrows(CancellationException::class.java) {
            rebuildCancellablePageRows((0 until 5000).toList(), mutableListOf<Int>(), {
                if (rebuilt >= 17) canceled = true
                if (canceled) throw CancellationException()
            }, { rebuilt++; it })
        }
        assertEquals(32, rebuilt)
        assert(rebuilt <= 32)
    }

    @Test fun `checks cancellation before first row`() {
        var rebuilt = 0
        assertThrows(CancellationException::class.java) {
            rebuildCancellablePageRows(listOf(1), mutableListOf<Int>(), { throw CancellationException() }, { rebuilt++; it })
        }
        assertEquals(0, rebuilt)
    }

    @Test fun `checks cancellation after final row`() {
        var checks = 0
        val result = mutableListOf<Int>()
        assertThrows(CancellationException::class.java) {
            rebuildCancellablePageRows(listOf(1), result, { if (++checks == 3) throw CancellationException() }, { it })
        }
        assertEquals(listOf(1), result)
    }
}
