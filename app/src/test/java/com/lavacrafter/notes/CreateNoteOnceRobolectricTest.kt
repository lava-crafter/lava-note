// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-mdpi")
class CreateNoteOnceRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theCreateButtonMakesNoSecondNoteUntilTheFirstIsOpen() {
        val container = AppContainer(compose.activity.applicationContext)
        val library = container.viewModelFactory.libraryFactory(LibraryRoot.Home).create(LibraryViewModel::class.java)
        val workspace = container.viewModelFactory.create(WorkspaceViewModel::class.java)
        val store = ViewModelStore().apply { put("library", library); put("workspace", workspace) }
        val opening = mutableListOf<Long>()
        val opened = CompletableDeferred<Unit>()
        try {
            compose.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    HomeRoute(
                        onNavigateToCanvas = {},
                        windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT),
                        viewModel = library,
                        pdfImportCoordinator = container.libraryPdfImportCoordinator,
                        stagePdfImportPreview = { null },
                        workspaceViewModel = workspace,
                        onNavigateToWorkspace = {},
                        onOpenNewNote = { opening += it; opened.await() },
                    )
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("library-create-fab", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            fun tapCreate() = compose.onNodeWithTag("library-create-fab", useUnmergedTree = true).performClick()

            tapCreate()
            compose.waitUntil(10_000) { opening.size == 1 }
            tapCreate()
            compose.waitForIdle()
            Thread.sleep(500)
            compose.waitForIdle()
            assertEquals("a second note while the first is opening", 1, opening.size)

            // Once that is over, the button works again.
            opened.complete(Unit)
            compose.waitForIdle()
            tapCreate()
            compose.waitUntil(10_000) { opening.size == 2 }
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }
}
