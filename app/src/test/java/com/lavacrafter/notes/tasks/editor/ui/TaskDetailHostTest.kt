// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.view.WindowInsetsControllerCompat
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskDetailHostTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theSystemBarIconsContrastWithTheEditor() {
        var dark by mutableStateOf(false)
        compose.setContent {
            MaterialTheme(if (dark) darkColorScheme() else lightColorScheme()) {
                TaskDetailHost(LavaWindowClass.Compact, onDismiss = {}) {}
            }
        }
        assertEquals(true to true, darkIcons())
        compose.runOnIdle { dark = true }
        assertEquals(false to false, darkIcons())
    }

    /** Whether the status bar and the navigation bar draw dark icons over the dialog. */
    private fun darkIcons(): Pair<Boolean, Boolean> = compose.runOnIdle {
        val window = ShadowDialog.getLatestDialog().window!!
        WindowInsetsControllerCompat(window, window.decorView).let {
            it.isAppearanceLightStatusBars to it.isAppearanceLightNavigationBars
        }
    }
}
