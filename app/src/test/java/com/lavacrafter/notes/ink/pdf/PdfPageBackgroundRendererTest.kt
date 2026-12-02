// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPageBackgroundRendererTest {
    private val revision = PdfSourceRevision("/notes/7/pdf/document.pdf", 1_024L, 200L)
    private val identity = PdfPageIdentity(7L, "pdf/document.pdf", 3)
    private val page = PdfPageTileRect(0f, 0f, 1_000f, 1_400f)
    private val visible = PdfPageTileRect(100f, 200f, 700f, 1_000f)
    private val targetBucket = PdfScaleBucketId(2_000)
    private val fallbackBucket = PdfScaleBucketId(1_600)

    @Test
    fun planMatchesOnlyItsSourceLayoutAndViewportVersion() {
        val plan = plan()

        assertTrue(
            plan.matchesSourceAndLayout(
                noteId = 7L,
                branchId = "main",
                documentPageIndex = 4,
                pageId = 44L,
                pageContentUpdatedAt = 123L,
                sourcePath = "pdf/document.pdf",
                sourcePageIndex = 3,
                layoutRenderSignature = 99,
                pageRectDocument = PdfPageTileRect(25f, 2_000f, 1_025f, 3_400f),
                pageRectLocal = page,
            ),
        )
        assertTrue(plan.matchesViewport(viewportId = 8L, viewportGeneration = 12L, visiblePageRect = visible))
        assertTrue(plan.canPresentHighIn(viewportId = 8L))

        assertFalse(plan.matchesViewport(viewportId = 8L, viewportGeneration = 13L, visiblePageRect = visible))
        // Plan freshness and the validity of the cached page tiles are different contracts.
        assertTrue(plan.canPresentHighIn(viewportId = 8L))
        assertFalse(plan.matchesViewport(viewportId = 9L, viewportGeneration = 12L, visiblePageRect = visible))
        assertFalse(plan.canPresentHighIn(viewportId = 9L))
        assertFalse(
            plan.matchesViewport(
                viewportId = 8L,
                viewportGeneration = 12L,
                visiblePageRect = visible.copy(right = visible.right + 1f),
            ),
        )
        assertFalse(
            plan.matchesSourceAndLayout(
                noteId = 7L,
                branchId = "main",
                documentPageIndex = 4,
                pageId = 44L,
                pageContentUpdatedAt = 123L,
                sourcePath = "pdf/replaced.pdf",
                sourcePageIndex = 3,
                layoutRenderSignature = 99,
                pageRectDocument = PdfPageTileRect(25f, 2_000f, 1_025f, 3_400f),
                pageRectLocal = page,
            ),
        )
        assertFalse(
            plan.matchesSourceAndLayout(
                noteId = 7L,
                branchId = "other",
                documentPageIndex = 4,
                pageId = 44L,
                pageContentUpdatedAt = 123L,
                sourcePath = "pdf/document.pdf",
                sourcePageIndex = 3,
                layoutRenderSignature = 99,
                pageRectDocument = PdfPageTileRect(25f, 2_000f, 1_025f, 3_400f),
                pageRectLocal = page,
            ),
        )
        assertFalse(
            plan.matchesSourceAndLayout(
                noteId = 7L,
                branchId = "main",
                documentPageIndex = 4,
                pageId = 44L,
                pageContentUpdatedAt = 123L,
                sourcePath = "pdf/document.pdf",
                sourcePageIndex = 3,
                layoutRenderSignature = 99,
                pageRectDocument = PdfPageTileRect(25f, 2_001f, 1_025f, 3_401f),
                pageRectLocal = page,
            ),
        )
        assertFalse(
            plan.matchesSourceAndLayout(
                noteId = 7L,
                branchId = "main",
                documentPageIndex = 4,
                pageId = 44L,
                pageContentUpdatedAt = 123L,
                sourcePath = "pdf/document.pdf",
                sourcePageIndex = 3,
                layoutRenderSignature = 100,
                pageRectDocument = PdfPageTileRect(25f, 2_000f, 1_025f, 3_400f),
                pageRectLocal = page,
            ),
        )
        assertFalse(
            plan.matchesSourceAndLayout(
                noteId = 7L,
                branchId = "main",
                documentPageIndex = 4,
                pageId = 44L,
                pageContentUpdatedAt = 124L,
                sourcePath = "pdf/document.pdf",
                sourcePageIndex = 3,
                layoutRenderSignature = 99,
                pageRectDocument = PdfPageTileRect(25f, 2_000f, 1_025f, 3_400f),
                pageRectLocal = page,
            ),
        )
    }

    @Test
    fun planCarriesPreparedTargetAndFallbackGeometry() {
        val plan = plan()

        assertEquals(targetBucket, plan.targetBucket)
        assertEquals(fallbackBucket, plan.fallbackBucket)
        assertEquals(plan.targetVisibleTileKeys, plan.targetTiles.map { it.key })
        assertEquals(plan.fallbackVisibleTileKeys, plan.fallbackTiles.map { it.key })
        assertTrue(plan.targetTiles.all { it.pageLocalRect.width > 0f && it.pageLocalRect.height > 0f })
        assertTrue(plan.fallbackTiles.all { it.pageLocalRect.width > 0f && it.pageLocalRect.height > 0f })
        assertTrue(plan.targetTiles.all { it.key.sourceRevision == revision })
        assertTrue(plan.fallbackTiles.all { it.key.sourceRevision == revision })
    }

    @Test
    fun oldViewportPlanKeepsOverlappingHighButLeavesNewlyEnteredAreaForBase() {
        val plan = plan()
        val moved = visible.copy(left = 600f, right = 950f)

        assertFalse(plan.matchesViewport(8L, 13L, moved))
        assertTrue(plan.canPresentHighIn(8L))
        val overlapping = plan.targetTiles.filter { it.intersects(moved) }
        assertTrue(overlapping.isNotEmpty())
        assertTrue(overlapping.all { it.pageLocalRect.left < visible.right })
        val newlyEntered = PdfTilePlanner.plan(
            pageRect = page,
            visiblePageRect = moved,
            identity = identity,
            sourceRevision = revision,
            scaleBucketId = targetBucket,
        ).visibleTileKeys.toSet() - plan.targetVisibleTileKeys.toSet()
        assertTrue(newlyEntered.isNotEmpty())
        assertTrue(newlyEntered.none { key -> key in overlapping.map { it.key } })
    }

    private fun plan(): PdfDrawPlan {
        val targetKeys = PdfTilePlanner.plan(
            pageRect = page,
            visiblePageRect = visible,
            identity = identity,
            sourceRevision = revision,
            scaleBucketId = targetBucket,
        ).visibleTileKeys
        val fallbackKeys = PdfTilePlanner.plan(
            pageRect = page,
            visiblePageRect = visible,
            identity = identity,
            sourceRevision = revision,
            scaleBucketId = fallbackBucket,
        ).visibleTileKeys
        return PdfDrawPlan(
            noteId = 7L,
            branchId = "main",
            documentPageIndex = 4,
            pageId = 44L,
            pageContentUpdatedAt = 123L,
            identity = identity,
            sourceRevision = revision,
            viewportId = 8L,
            viewportGeneration = 12L,
            demandRevision = 5L,
            layoutRenderSignature = 99,
            motionState = PdfViewportMotionState.SETTLED,
            desiredTargetBucket = targetBucket,
            targetBucket = targetBucket,
            fallbackBucket = fallbackBucket,
            targetTiles = pdfDrawTiles(targetKeys, page),
            fallbackTiles = pdfDrawTiles(fallbackKeys, page),
            pageRectDocument = PdfPageTileRect(25f, 2_000f, 1_025f, 3_400f),
            pageRectLocal = page,
            visiblePageRect = visible,
            targetScale = 2f,
            targetVisibleWorkingSetBytes = 4_000_000L,
        )
    }
}
