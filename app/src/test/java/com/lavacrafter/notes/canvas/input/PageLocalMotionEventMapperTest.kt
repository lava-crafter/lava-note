// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageLocalMotionEventMapperTest {
    @Test
    fun latePageMappingUsesPreciseViewportOriginInsteadOfRoundedOffset() {
        val viewport = CanvasViewportTransform(
            scale = 4f,
            offsetX = 0f,
            offsetY = -400_000_000f,
            screenOriginDocumentX = 32.25,
            screenOriginDocumentY = 100_000_000.125,
        )
        val pageRect = RectF(32f, 100_000_000f, 1032f, 100_001_000f)
        val event = motionEvent(x = 12f, y = 8f)

        val pageLocalEvent = PageLocalMotionEventMapper.createPageLocalEvent(event, viewport, pageRect)

        try {
            assertEquals(3.25f, pageLocalEvent.x, 0.0001f)
            assertEquals(2.125f, pageLocalEvent.y, 0.0001f)
        } finally {
            pageLocalEvent.recycle()
            event.recycle()
        }
    }

    private fun motionEvent(x: Float, y: Float): MotionEvent {
        val pointerProperties = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            }
        )
        val pointerCoords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
            }
        )
        return MotionEvent.obtain(
            0L,
            0L,
            MotionEvent.ACTION_DOWN,
            1,
            pointerProperties,
            pointerCoords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_STYLUS,
            0,
        )
    }
}
