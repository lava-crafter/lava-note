// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class CanvasInkRendererCacheTest {
    private data class Renderer(val forcePath: Boolean)

    @Test fun mixedCanvasTypesReuseOnlyTheirOwnStrategy() {
        val created = mutableListOf<Renderer>()
        val cache = CanvasInkRendererCache { forcePath -> Renderer(forcePath).also(created::add) }
        val software = cache.renderer(hardwareAccelerated = false)
        repeat(100) { assertSame(software, cache.renderer(hardwareAccelerated = false)) }
        val hardware = cache.renderer(hardwareAccelerated = true)
        repeat(100) {
            assertSame(software, cache.renderer(hardwareAccelerated = false))
            assertSame(hardware, cache.renderer(hardwareAccelerated = true))
        }
        assertNotSame(software, hardware)
        assertEquals(listOf(true, false), created.map { it.forcePath })
    }

    @Test fun clearingAnOwnerDropsBothCaches() {
        val created = mutableListOf<Renderer>()
        val cache = CanvasInkRendererCache { forcePath -> Renderer(forcePath).also(created::add) }
        val software = cache.renderer(false)
        val hardware = cache.renderer(true)
        cache.clear()
        cache.clear()
        assertNotSame(software, cache.renderer(false))
        assertNotSame(hardware, cache.renderer(true))
        assertEquals(listOf(true, false, true, false), created.map { it.forcePath })
    }

    @Test fun failedCreationDoesNotPublishTheOtherStrategyOrCacheFailure() {
        var fail = true
        val created = mutableListOf<Boolean>()
        val cache = CanvasInkRendererCache { forcePath ->
            created += forcePath
            if (fail) throw IllegalStateException("factory failed")
            Renderer(forcePath)
        }
        try {
            cache.renderer(false)
            throw AssertionError("factory failure was hidden")
        } catch (_: IllegalStateException) { }
        fail = false
        assertEquals(true, cache.renderer(false).forcePath)
        assertEquals(false, cache.renderer(true).forcePath)
        assertEquals(listOf(true, true, false), created)
    }
}
