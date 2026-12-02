// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.geometry

import android.graphics.PointF
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoordinateMapperTest {
    @Test
    fun documentPointRoundTripsThroughPageLocalSpace() {
        val pageRect = RectF(120f, 340f, 620f, 940f)
        val documentPoint = PointF(180f, 410f)

        val pageLocalPoint = CoordinateMapper.documentToPageLocal(documentPoint, pageRect)
        val restoredPoint = CoordinateMapper.pageLocalToDocument(pageLocalPoint, pageRect)

        assertEquals(60f, pageLocalPoint.x, 0.001f)
        assertEquals(70f, pageLocalPoint.y, 0.001f)
        assertEquals(documentPoint.x, restoredPoint.x, 0.001f)
        assertEquals(documentPoint.y, restoredPoint.y, 0.001f)
    }

    @Test
    fun documentRectRoundTripsThroughPageLocalSpace() {
        val pageRect = RectF(200f, 500f, 800f, 1400f)
        val documentRect = RectF(260f, 640f, 420f, 880f)

        val pageLocalRect = CoordinateMapper.documentRectToPageLocal(documentRect, pageRect)
        val restoredRect = CoordinateMapper.pageLocalRectToDocument(pageLocalRect, pageRect)

        assertEquals(60f, pageLocalRect.left, 0.001f)
        assertEquals(140f, pageLocalRect.top, 0.001f)
        assertEquals(220f, pageLocalRect.right, 0.001f)
        assertEquals(380f, pageLocalRect.bottom, 0.001f)
        assertEquals(documentRect.left, restoredRect.left, 0.001f)
        assertEquals(documentRect.top, restoredRect.top, 0.001f)
        assertEquals(documentRect.right, restoredRect.right, 0.001f)
        assertEquals(documentRect.bottom, restoredRect.bottom, 0.001f)
    }

    @Test
    fun documentRectRoundTripsThroughPageLocalSpaceOnLatePages() {
        val pageRect = RectF(0f, 16_790_000f, 1080f, 16_791_920f)
        val documentRect = RectF(24f, 16_790_512f, 160f, 16_790_768f)

        val pageLocalRect = CoordinateMapper.documentRectToPageLocal(documentRect, pageRect)
        val restoredRect = CoordinateMapper.pageLocalRectToDocument(pageLocalRect, pageRect)

        assertEquals(24f, pageLocalRect.left, 0.001f)
        assertEquals(512f, pageLocalRect.top, 0.001f)
        assertEquals(160f, pageLocalRect.right, 0.001f)
        assertEquals(768f, pageLocalRect.bottom, 0.001f)
        assertEquals(documentRect.left, restoredRect.left, 0.001f)
        assertEquals(documentRect.top, restoredRect.top, 0.001f)
        assertEquals(documentRect.right, restoredRect.right, 0.001f)
        assertEquals(documentRect.bottom, restoredRect.bottom, 0.001f)
    }
}
