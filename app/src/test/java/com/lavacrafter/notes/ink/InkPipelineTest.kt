// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import com.lavacrafter.notes.ink.history.BaseHighInkHistoryRenderer
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InkPipelineTest {
    @Test
    fun factoryCreatesBaseHighHistoryRenderer() {
        val renderer = InkBackendFactory.createHistoryRenderer(RuntimeEnvironment.getApplication())
        try {
            assertTrue(renderer is BaseHighInkHistoryRenderer)
        } finally {
            renderer.close()
        }
    }
}
