package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathWorkspaceRepositoryTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private var noteId = 0L

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        repository = NoteContentRepository(context, StrokeManager())
        fileStore = NoteContentFileStore(context)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
    }

    @After
    fun tearDown() {
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun workspacePagesAreSharedWhileEmbedPlacementsRemainBranchLocal() = runBlocking {
        val notePage = repository.loadPageContents(noteId).single()
        val workspace = requireNotNull(repository.createMathWorkspace(noteId, "Geometry"))
        val firstWorkspacePage = repository.loadMathWorkspacePages(noteId, workspace.workspaceId).single()
        val secondWorkspacePage = requireNotNull(repository.createMathWorkspacePage(noteId, workspace.workspaceId, "Second"))

        repository.saveMathWorkspaceWidgets(
            noteId,
            workspace.workspaceId,
            firstWorkspacePage.workspacePageId,
            listOf(
                MathWidget(
                    id = 100L,
                    geoObjects = listOf(GeoObject.Point(1.0, 2.0)),
                    storageRole = MathWidgetStorageRole.WORKSPACE,
                ),
            ),
        )
        repository.saveMathWorkspaceWidgets(
            noteId,
            workspace.workspaceId,
            secondWorkspacePage.workspacePageId,
            listOf(
                MathWidget(
                    id = 101L,
                    geoObjects = listOf(GeoObject.Point(3.0, 4.0)),
                    storageRole = MathWidgetStorageRole.WORKSPACE,
                ),
            ),
        )

        val embed = MathWidget(
            id = 200L,
            bounds = RectF(10f, 10f, 100f, 100f),
            notePageId = notePage.pageId,
            workspaceId = workspace.workspaceId,
            workspacePageId = secondWorkspacePage.workspacePageId,
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
        )
        repository.saveMathWidgets(noteId, listOf(embed))
        val duplicated = repository.duplicateNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID, "Copy")

        assertEquals(2, repository.loadMathWorkspacePages(noteId, workspace.workspaceId).size)
        assertEquals(1, repository.loadMathWorkspaceWidgets(noteId, workspace.workspaceId, firstWorkspacePage.workspacePageId).size)
        assertEquals(1, repository.loadMathWorkspaceWidgets(noteId, workspace.workspaceId, secondWorkspacePage.workspacePageId).size)

        val warning = repository.deleteMathWorkspacePage(
            noteId,
            workspace.workspaceId,
            secondWorkspacePage.workspacePageId,
        )
        assertTrue(warning.requiresConfirmation)
        assertEquals(2, warning.referenceCount)
        assertFalse(warning.deleted)

        val deleted = repository.deleteMathWorkspacePage(
            noteId,
            workspace.workspaceId,
            secondWorkspacePage.workspacePageId,
            confirmReferencedEmbeds = true,
        )
        assertTrue(deleted.deleted)
        assertEquals(2, deleted.referenceCount)
        assertEquals(1, repository.loadMathWorkspacePages(noteId, workspace.workspaceId).size)
        assertTrue(repository.loadNoteBranchContent(noteId, duplicated.branchId).mathWidgets.none { it.id == embed.id })
    }
}
