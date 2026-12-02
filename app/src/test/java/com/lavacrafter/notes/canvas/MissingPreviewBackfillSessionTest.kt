// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissingPreviewBackfillSessionTest {
    @Test
    fun refreshesMissingPreviewOnlyOncePerLoadedBranch() {
        val session = MissingPreviewBackfillSession()
        val missingPreview = loadResult(previewMissing = true, contentLoaded = true)

        assertTrue(session.shouldRefresh("main", missingPreview))
        assertFalse(session.shouldRefresh("main", missingPreview))
        assertTrue(session.shouldRefresh("feature", missingPreview))
    }

    @Test
    fun skipsValidPreviewAndFailedLoadWithoutConsumingFutureBackfill() {
        val session = MissingPreviewBackfillSession()

        assertFalse(session.shouldRefresh("main", loadResult(previewMissing = false, contentLoaded = true)))
        assertFalse(session.shouldRefresh("main", loadResult(previewMissing = true, contentLoaded = false)))
        assertTrue(session.shouldRefresh("main", loadResult(previewMissing = true, contentLoaded = true)))
    }

    @Test
    fun refreshesStalePreviewOncePerBranchButNotACurrentOne() {
        val session = MissingPreviewBackfillSession()
        val current = loadResult(previewMissing = false, contentLoaded = true)

        assertFalse(session.shouldRefresh("main", current))
        assertTrue(session.shouldRefresh("main", current.copy(previewStale = true)))
        assertFalse(session.shouldRefresh("main", current.copy(previewStale = true)))
        assertFalse(session.shouldRefresh("other", current.copy(previewStale = true, contentLoaded = false)))
    }

    private fun loadResult(previewMissing: Boolean, contentLoaded: Boolean) = CanvasLoadResult(
        savedCanvasWidth = null,
        savedCanvasHeight = null,
        savedCanvasPageHeight = null,
        pendingOperationCount = 0,
        previewMissing = previewMissing,
        contentLoaded = contentLoaded,
    )
}
