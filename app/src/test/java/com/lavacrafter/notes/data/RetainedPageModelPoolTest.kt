// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RetainedPageModelPoolTest {
    @Test
    fun `take moves an entry out while peek leaves it for a reopen`() {
        val pool = RetainedPageModelPool(maxBytes = { Long.MAX_VALUE })
        val page = page(pageId = 2L, strokes = 3)
        pool.retain(1L, "main", listOf(page, page(pageId = 3L, strokes = 0)))

        assertSame(page.strokes, pool.peek(1L, "main", 2L))
        assertNull(pool.peek(1L, "other", 2L))
        assertNull(pool.peek(1L, "main", 3L)) // Empty pages are not worth retaining.
        assertSame(page.strokes, pool.take(1L, "main", 2L))
        assertNull(pool.take(1L, "main", 2L))
        assertEquals(0L, pool.retainedBytes())
    }

    @Test
    fun `byte cap evicts least recently used pages first`() {
        val one = estimatePageBytes(page(pageId = 1L, strokes = 2))
        val pool = RetainedPageModelPool(maxBytes = { one * 2 })
        pool.retain(1L, "main", listOf(page(1L, 2), page(2L, 2)))
        pool.peek(1L, "main", 1L) // Page 1 is now the most recently used.
        pool.retain(1L, "main", listOf(page(3L, 2)))

        assertNull(pool.peek(1L, "main", 2L))
        assertEquals(2, listOf(1L, 3L).count { pool.peek(1L, "main", it) != null })
        assertEquals(one * 2, pool.retainedBytes())
    }

    @Test
    fun `memory pressure and deletion release retained pages`() {
        val pool = RetainedPageModelPool(maxBytes = { Long.MAX_VALUE })
        pool.retain(1L, "main", listOf(page(1L, 1)))
        pool.retain(1L, "draft", listOf(page(1L, 1)))
        pool.retain(2L, "main", listOf(page(1L, 1)))

        pool.trimMemory(5) // RUNNING_MODERATE keeps the pool.
        pool.forget(1L, "draft")
        assertNull(pool.peek(1L, "draft", 1L))
        assertEquals(2, listOf(1L, 2L).count { pool.peek(it, "main", 1L) != null })

        pool.forget(2L)
        pool.trimMemory(20) // UI_HIDDEN
        assertNull(pool.peek(1L, "main", 1L))
        assertEquals(0L, pool.retainedBytes())
    }

    private fun page(pageId: Long, strokes: Int) = DocumentPageSnapshot(
        pageIndex = pageId.toInt(),
        pageId = pageId,
        strokes = (1..strokes).map { id ->
            Stroke(
                id = id,
                brush = Brush(type = ToolType.PEN, color = 0, size = 1f),
                inkStroke = allocateWithoutConstructor(InkStroke::class.java),
                points = listOf(StrokePoint(0f, 0f, 1f, 0L)),
                pageIndex = pageId.toInt(),
            )
        },
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
