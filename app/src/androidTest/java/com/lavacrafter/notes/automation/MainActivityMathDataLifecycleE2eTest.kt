// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.library.LibraryRepository
import kotlinx.coroutines.runBlocking
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C3-4: one math source with two embeds and ink on the page. The note is duplicated (the
 * library menu's action, called on the app's library repository); the copy's embeds resolve against the copy's own source (editing it leaves the
 * original alone) and its ink is kept. The original goes to the trash and is restored with its
 * embeds, source, exact values and ink. (Branch copies with notePageId remapping, shared sources
 * across branches and library backup are covered at repository level: NoteBranchIsolationTest,
 * MathWorkspaceRepositoryTest, NoteLibraryBackupServiceTest.)
 */
@LargeTest
class MainActivityMathDataLifecycleE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-data")

    @Test fun duplicatedNoteOwnsItsSourceAndTrashRestoreKeepsEverything() = with(driver) {
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C3-DATA-01", "Math data lifecycle", "1/3", "1/2")
        fixture.seedStroke(s.noteId, listOf(Offset(100f, 1300f), Offset(600f, 1350f)))
        openNote(s.noteId)
        val first = embedFromMathPage(fixture, s)
        val second = embedFromMathPage(fixture, s)
        assertNotEquals(first.id, second.id)
        val embeds = fixture.mathWidgets(s.noteId)
        assertEquals(2, embeds.size)
        assertTrue(embeds.all { it.embedSourceWidgetIds == listOf(s.a.id) && it.workspacePageId == s.page.workspacePageId })
        screenshot("1-two-embeds.png")

        // Duplicate (the library menu's action), through the app's library repository.
        val notes = fixture.database.noteDao()
        val app = compose.activity.application as LavaNoteApplication
        val library = LibraryRepository(notes, NoteContentFileStore(context), AppPreferences(context), fixture.database, app.appContainer.targetLifecycle)
        val workspace = compose.runOnIdle { ViewModelProvider(compose.activity, app.appContainer.viewModelFactory)[WorkspaceViewModel::class.java] }
        val before = runBlocking { notes.getAllNotesSnapshot() }.map { it.id }.toSet()
        runBlocking { library.duplicateNote(notes.getNoteById(s.noteId)!!) }
        val copyId = runBlocking { notes.getAllNotesSnapshot() }.single { it.id !in before }.id
        fun open(noteId: Long) {
            val result = runBlocking { workspace.openNote(noteId) }
            assertTrue("$result", result == OpenNoteResult.Opened || result == OpenNoteResult.Activated)
            waitCanvas()
        }

        // The copy: two embeds of its own source, same placements, ink kept.
        val copyEmbeds = fixture.mathWidgets(copyId)
        assertEquals(embeds.map { it.bounds }.toSet(), copyEmbeds.map { it.bounds }.toSet())
        assertEquals(1, fixture.strokeCount(copyId))
        assertEquals("1/3", source(s, copyId).pointExact("x"))
        open(copyId)
        compose.waitUntil(15_000) { runCatching { copyEmbeds.all { canvasWidgetScreenBounds(it.id).width() > 0f } }.getOrDefault(false) }
        openMathWorkspaceFromCanvasMenu()
        editPoint(source(s, copyId), R.string.math_x, "1/5")
        waitSourceX(s, "1/5", copyId)
        assertEquals("the original's source is its own", "1/3", source(s).pointExact("x"))
        waitKeyboardClosed()
        tapNode(compose.onNodeWithContentDescription(label(R.string.math_back)))
        waitCanvas()
        screenshot("2-copy-edited.png")

        // Trash the original (the library menu's action), then restore it.
        runBlocking { library.deleteNote(notes.getNoteById(s.noteId)!!) }
        assertTrue(runBlocking { notes.getNoteById(s.noteId) }!!.deletedAt != null)
        runBlocking { library.restoreNote(notes.getNoteById(s.noteId)!!) }
        assertEquals(null, runBlocking { notes.getNoteById(s.noteId) }!!.deletedAt)

        assertEquals(embeds.map { it.id to it.bounds }.toSet(), fixture.mathWidgets(s.noteId).map { it.id to it.bounds }.toSet())
        assertEquals(1, fixture.strokeCount(s.noteId))
        assertEquals("1/3", source(s).pointExact("x"))
        assertEquals("1/2", source(s).pointExact("y"))
        open(s.noteId)
        compose.waitUntil(15_000) { runCatching { embeds.all { canvasWidgetScreenBounds(it.id).width() > 0f } }.getOrDefault(false) }
        screenshot("3-restored.png")
    }
}
