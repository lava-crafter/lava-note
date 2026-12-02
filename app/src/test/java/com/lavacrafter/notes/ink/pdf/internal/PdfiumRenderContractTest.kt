// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfiumRenderContractTest {
    @Test
    fun allRasterKindsUseVisibleAnnotationsAndNoTextMask() {
        assertTrue(PdfiumRenderContract.RENDER_ANNOTATIONS)
        assertFalse(PdfiumRenderContract.TEXT_MASK)
    }

    @Test
    fun transformPreservesPageOffsetAndScale() {
        val transform = PdfiumRenderContract.transform(renderScale = 2f, offsetX = -40f, offsetY = -70f)

        assertEquals(2f, transform.scale, 0.001f)
        assertEquals(-40f, transform.offsetX, 0.001f)
        assertEquals(-70f, transform.offsetY, 0.001f)
    }

    @Test
    fun transformNeverUsesANonPositiveScale() {
        val transform = PdfiumRenderContract.transform(renderScale = 0f, offsetX = 0f, offsetY = 0f)

        assertEquals(0.001f, transform.scale, 0.0001f)
    }
}
