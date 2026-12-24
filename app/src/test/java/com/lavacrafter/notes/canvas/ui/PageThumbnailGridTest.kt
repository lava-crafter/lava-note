// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.design.component.dragScrollSpeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageThumbnailGridTest {
    @Test
    fun aMovedPageHasTheGivenIndexInTheNewOrder() {
        val pages = listOf(1L, 2L, 3L, 4L, 5L)
        assertEquals(listOf(3L, 1L, 2L, 4L, 5L), pageOrderWith(pages, 3, 0))
        assertEquals(listOf(1L, 2L, 4L, 5L, 3L), pageOrderWith(pages, 3, 4))
        assertEquals(listOf(2L, 1L, 3L, 4L, 5L), pageOrderWith(pages, 1, 1))
        assertEquals(listOf(1L, 2L, 4L, 5L, 3L), pageOrderWith(pages, 3, 99))
        assertEquals(pages, pageOrderWith(pages, 3, 2))
    }

    @Test
    fun theCardHasTwoColumnsAndASheetMoreWhereTheyFit() {
        assertEquals(2, pageGridColumns(150.dp))
        assertEquals(2, pageGridColumns(284.dp))
        assertEquals(3, pageGridColumns(336.dp))
        assertEquals(4, pageGridColumns(500.dp))
    }

    @Test
    fun rowsCountTheHeaderAsTheFirst() {
        assertEquals(listOf(0, 1, 1, 2, 2, 3), (0..5).map { pageGridRow(it, 2) })
        assertEquals(listOf(0, 1, 3, 5), (0..3).map { pageGridRowStart(it, 2) })
        assertEquals(listOf(0, 1, 4, 7), (0..3).map { pageGridRowStart(it, 3) })
    }

    @Test
    fun onlyTheEdgesScrollAndFasterTheCloserThePageIs() {
        fun speed(y: Float) = dragScrollSpeed(y, height = 400f, edge = 50f, maxSpeed = 1000f)
        assertEquals(0f, speed(50f))
        assertEquals(0f, speed(200f))
        assertEquals(0f, speed(350f))
        assertTrue(speed(10f) < speed(40f) && speed(40f) < 0f)
        assertTrue(speed(390f) > speed(360f) && speed(360f) > 0f)
        assertEquals(1000f, speed(900f))
        assertEquals(-1000f, speed(-900f))
        assertEquals(0f, dragScrollSpeed(10f, height = 0f, edge = 50f, maxSpeed = 1000f))
    }
}
