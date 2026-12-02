// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * C3-1: a canvas selection made while the editor is open (here the first point of a line, at a
 * coordinate that is not a short decimal) settles. The editor and the page used to keep
 * overwriting each other's draft every frame, at full CPU, once a selection arrived.
 */
@RunWith(AndroidJUnit4::class)
class MathEditorSelectionSyncDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aCanvasSelectionWhileTheEditorIsOpenSettlesAndIsKept() {
        val a = createMathPointWidgetAt(MathPoint(1.0 / 3.0, -5.0)).copy(id = 8)
        val b = createMathPointWidgetAt(MathPoint(2.0, -6.0)).copy(id = 9)
        val widgets = listOf(a, b)
        // The page's side, as MathPageScreen keeps it: the request and the retained editor draft.
        var request by mutableStateOf(MathEditorDraft.fromRequest(
            defaultMathEditorRequest(MathEditorOperation.LINE, Offset.Zero, null, widgets)).request)
        var draft by mutableStateOf<MathEditorDraft?>(MathEditorDraft.fromRequest(request))
        var emits = 0
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathEditorDialog(true, request, widgets, onDismiss = {},
                onRequestChange = { emits++; val next = MathEditorDraft.fromRequest(it); request = next.request; draft = next },
                onCreateWidgets = {}, retainedDraft = draft,
                onDraftChange = { next -> if (next != null) { request = next.request; draft = next } })
        } }
        compose.waitForIdle()

        // The page commits a tap on A: selection and line start, as commitMathSelection does.
        compose.runOnIdle {
            val selected = MathEditorDraft.fromRequest(request.copy(selectedWidgetIds = listOf(a.id), selectedWidgetIndex = 0,
                lineStart = MathPoint(1.0 / 3.0, -5.0)))
            request = selected.request; draft = selected
            emits = 0
        }
        compose.waitForIdle() // never became idle before the fix
        Thread.sleep(1_000)
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue("the editor and the page keep exchanging drafts: $emits emissions", emits < 10)
            assertEquals(listOf(a.id), request.selectedWidgetIds)
            assertEquals(MathPoint(1.0 / 3.0, -5.0), request.lineStart)
            assertEquals("0.3333333333333333", draft!!.lineStartX)
        }
    }
}
