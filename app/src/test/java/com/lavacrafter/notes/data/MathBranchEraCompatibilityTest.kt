// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.RectF
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Builds of feat/math-plugin-migration before main was merged wrote [MathSnapshot] with the migration's
 * fields where main's next-ID counters now are (kotlinx ProtoBuf numbers fields by position). The user
 * accepted losing that test data, but such math must not keep a note from opening: it is quarantined and
 * the note opens without it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class MathBranchEraCompatibilityTest {
    /** MathSnapshot as those builds declared it. */
    @Serializable
    private data class BranchEraMathSnapshot(
        val version: Int = 7,
        val widgets: List<MathWidgetData> = emptyList(),
        val workspaces: List<MathWorkspaceData> = emptyList(),
        val workspacePages: List<MathWorkspacePageData> = emptyList(),
        val sourceId: String = "",
        val sourceRevision: Long = 0,
        val legacySourceSha256: String = "",
    )

    private val context = RuntimeEnvironment.getApplication()
    private val fileStore = NoteContentFileStore(context)
    private val noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE

    @Before fun setUp() { PageMetadataStore(fileStore, ProtoBuf).initializeNote(noteId, NotePageDefaults()) }
    @After fun tearDown() { fileStore.deleteNoteFiles(noteId) }

    private fun rewriteAsBranchEra(file: File) {
        val current = ProtoBuf.decodeFromByteArray(MathSnapshot.serializer(), GZIPInputStream(file.inputStream()).use { it.readBytes() })
        val old = BranchEraMathSnapshot(9, current.widgets, current.workspaces, current.workspacePages,
            sourceId = UUID.randomUUID().toString(), sourceRevision = 3, legacySourceSha256 = "")
        file.writeBytes(ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(ProtoBuf.encodeToByteArray(BranchEraMathSnapshot.serializer(), old)) }
        }.toByteArray())
    }

    @Test fun aNoteWithBranchEraMathOpensWithoutThatMath() = runBlocking {
        val repository = NoteContentRepository(context, StrokeManager())
        val page = repository.ensureDefaultMathWorkspacePage(noteId)!!
        val workspace = MathWidget(id = 5, bounds = RectF(0f, 0f, 100f, 100f), storageRole = MathWidgetStorageRole.WORKSPACE,
            workspaceId = page.workspaceId, workspacePageId = page.workspacePageId, geoObjects = listOf(GeoObject.Point(1.0, 2.0)))
        val onPage = MathWidget(id = 6, bounds = RectF(0f, 0f, 100f, 100f), storageRole = MathWidgetStorageRole.NOTE_PAGE,
            notePageId = repository.loadPageContents(noteId).first().pageId, pageIndex = 1, geoObjects = listOf(GeoObject.Point(3.0, 4.0)))
        repository.saveMathWidgets(noteId, listOf(workspace, onPage))
        repository.loadNote(noteId)
        val mathFiles = fileStore.noteDir(noteId).walkTopDown()
            .filter { it.isFile && it.name in setOf("math_snapshot.bin", "note_math_embeds.bin", "math.bin") }.toList()
        assertTrue("$mathFiles", mathFiles.any { it.name == "math_snapshot.bin" } && mathFiles.any { it.name == "note_math_embeds.bin" })
        mathFiles.forEach(::rewriteAsBranchEra)

        // A new process: nothing cached.
        val reopened = NoteContentRepository(context, StrokeManager())
        val loaded = reopened.loadNote(noteId)
        assertTrue(loaded.mathWidgets.isEmpty())
        assertTrue(reopened.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).isEmpty())
        // What could not be read was kept, not just dropped.
        val kept = fileStore.quarantineDir(noteId).listFiles().orEmpty().map { it.name }
        // The page's math.bin is the page store's to repair; the legacy branch math is no longer read.
        assertTrue("$kept", kept.any { "unreadable-math-source" in it } && kept.any { "page-store-repair" in it })
        // The note keeps working: new math saves and reads back.
        val math = reopened.ensureDefaultMathWorkspacePage(noteId)!!
        reopened.saveMathWidgets(noteId, listOf(workspace.copy(workspaceId = math.workspaceId, workspacePageId = math.workspacePageId)))
        assertEquals(listOf(5L), NoteContentRepository(context, StrokeManager())
            .loadMathWorkspaceWidgets(noteId, math.workspaceId, math.workspacePageId).map { it.id })
    }

    /** Files main wrote (its counters at positions 5-6) are read, and the counters survive the migration. */
    @Test fun mainWrittenMathKeepsItsCounters() = runBlocking {
        val file = fileStore.mathSnapshotFile(noteId).apply { parentFile!!.mkdirs() }
        val now = System.currentTimeMillis()
        val written = MathSnapshot(version = 7,
            workspaces = listOf(MathWorkspaceData(1, "Math", now, now, 0, lastOpenedWorkspacePageId = 1)),
            workspacePages = listOf(MathWorkspacePageData(1, 1, 0, createdAt = now, updatedAt = now)),
            nextWorkspaceId = 40, nextWorkspacePageId = 70)
        file.writeBytes(ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(ProtoBuf.encodeToByteArray(MathSnapshot.serializer(), written)) }
        }.toByteArray())
        val shared = SharedNoteContentStore(context, fileStore, ProtoBuf)
        assertEquals(70L, shared.createMathWorkspacePage(noteId, 1).workspacePageId)
        assertEquals(40L, shared.createMathWorkspace(noteId, "B").workspaceId)
    }
}
