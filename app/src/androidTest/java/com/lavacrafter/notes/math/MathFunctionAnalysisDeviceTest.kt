// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.math.compute.coordinateText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** P6-3: the production client negotiates math2/6 and gets exact conditions and holes over Binder. */
@RunWith(AndroidJUnit4::class)
class MathFunctionAnalysisDeviceTest {
    private val client = MathInputClient(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun conditionsAndHolesComeFromThePlugin() = runBlocking {
        val hole = client.analyzeGraph("y=\\frac{x^2-1}{x-1}-6", "x")!!
        assertTrue(hole.complete)
        assertEquals("x ≠ 1", hole.conditionsText())
        assertEquals("(1, -4)", hole.holes.single().coordinateText(false))
        val bound = client.analyzeGraph("x=\\sqrt{y-2}", "x")!!
        assertEquals("y ≥ 2", bound.conditionsText())
        assertTrue(bound.holes.isEmpty())
    }
}
