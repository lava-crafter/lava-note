// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.upsertMathEmbedWidget
import com.lavacrafter.notes.canvas.CanvasDocumentState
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

    /** P7-B2: a page's coordinate system is saved with the page and reaches its embeds when they load. */
    @Test
    fun pageCoordinatesAreSavedAndResolvedOntoTheirEmbeds() = runBlocking {
        val notePage = repository.loadPageContents(noteId).single()
        val page = repository.ensureDefaultMathWorkspacePage(noteId)
        repository.saveMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId,
            listOf(MathWidget(id = 100L, geoObjects = listOf(GeoObject.Point(1.0, 2.0)), storageRole = MathWidgetStorageRole.WORKSPACE)))
        val payload = MathEmbedInsertPayload(MathEmbedReturnTarget(noteId = noteId, notePageId = notePage.pageId, notePageIndex = 0,
            workspaceId = page.workspaceId, workspacePageId = page.workspacePageId, viewportCenterDocumentX = 500f, viewportCenterDocumentY = 500f),
            selectedRectLeft = 0f, selectedRectTop = 0f, selectedRectRight = 10f, selectedRectBottom = 10f)
        val pageRect = RectF(0f, 0f, 1000f, 1400f)
        repository.saveMathWidgets(noteId, upsertMathEmbedWidget(repository.loadMathWidgets(noteId), payload, pageRect, pageRect).widgets)
        fun embed() = runBlocking { repository.loadMathWidgets(noteId) }.single { it.isEmbedWidget() }
        assertEquals(null, embed().embedCoordinates)

        val polar = com.lavacrafter.notes.math.MathCoordinateSettings(polar = true,
            xStep = com.lavacrafter.notes.math.MathStep("2", 2.0, com.lavacrafter.notes.math.MathStepKind.RATIONAL, 2, 1))
        repository.saveMathPageCoordinates(noteId, page.workspaceId, page.workspacePageId, polar)
        assertEquals(polar, repository.loadMathWorkspacePages(noteId, page.workspaceId).single().coordinates)
        assertEquals(polar, embed().embedCoordinates)
        // The embed's own stored record never carries it; widgets on the page are unchanged.
        assertEquals(listOf(100L), repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).map { it.id })
        // Back to the default.
        repository.saveMathPageCoordinates(noteId, page.workspaceId, page.workspacePageId, com.lavacrafter.notes.math.MathCoordinateSettings.Default)
        assertEquals(null, repository.loadMathWorkspacePages(noteId, page.workspaceId).single().coordinates)
        assertEquals(null, embed().embedCoordinates)
    }

    /** P7-B2: an embed of an existing page with nothing on it (only its coordinate system) is not a missing source. */
    @Test
    fun anEmbedOfAnExistingEmptyPageIsNotMissing() = runBlocking {
        val notePage = repository.loadPageContents(noteId).single()
        val page = repository.ensureDefaultMathWorkspacePage(noteId)
        val polar = com.lavacrafter.notes.math.MathCoordinateSettings(polar = true)
        repository.saveMathPageCoordinates(noteId, page.workspaceId, page.workspacePageId, polar)
        val payload = MathEmbedInsertPayload(MathEmbedReturnTarget(noteId = noteId, notePageId = notePage.pageId, notePageIndex = 0,
            workspaceId = page.workspaceId, workspacePageId = page.workspacePageId, viewportCenterDocumentX = 500f, viewportCenterDocumentY = 500f),
            selectedRectLeft = 0f, selectedRectTop = 0f, selectedRectRight = 10f, selectedRectBottom = 10f)
        val pageRect = RectF(0f, 0f, 1000f, 1400f)
        repository.saveMathWidgets(noteId, upsertMathEmbedWidget(repository.loadMathWidgets(noteId), payload, pageRect, pageRect).widgets)
        val embed = repository.loadMathWidgets(noteId).single { it.isEmbedWidget() }
        assertFalse(embed.embedSourceMissing)
        assertTrue(embed.embedSourcePageExists)
        assertEquals(polar, embed.embedCoordinates)
        assertTrue(embed.geoObjects.isEmpty())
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
        repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 0)
        repository.loadPage(noteId, duplicated.branchId, 0)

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
        assertTrue(repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, 0).mathWidgets.none { it.id == embed.id })
        assertTrue(repository.loadPage(noteId, duplicated.branchId, 0).mathWidgets.none { it.id == embed.id })
        assertTrue(repository.loadNoteBranchContent(noteId, duplicated.branchId).mathWidgets.none { it.id == embed.id })
    }

    @Test
    fun importingTwoRegionsOfOneWorkspacePageSurvivesPageBackedLoadAndSourcePointEdit() = runBlocking {
        val page = repository.loadPageContents(noteId).single()
        // Activate the page shards before either import, as in a retained Canvas session.
        repository.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, page.pageIndex)
        val workspacePage = repository.ensureDefaultMathWorkspacePage(noteId)
        val point = GeoObject.Point(2.0, 3.0)
        repository.saveMathWorkspaceWidgets(
            noteId, workspacePage.workspaceId, workspacePage.workspacePageId,
            listOf(MathWidget(id = 101L, geoObjects = listOf(point), storageRole = MathWidgetStorageRole.WORKSPACE)),
        )
        val session = repository.openDocumentSession(noteId, DEFAULT_NOTE_BRANCH_ID)
        try {
            val demand = DocumentPageDemand("test", setOf(page.pageId))
            session.updateDemand(demand) // The Canvas already has this page in memory before import.
            val pageRect = RectF(0f, 0f, 1000f, 1000f)
            val payload = MathEmbedInsertPayload(
                MathEmbedReturnTarget(
                    noteId = noteId,
                    notePageId = page.pageId,
                    notePageIndex = 0,
                    workspaceId = workspacePage.workspaceId,
                    workspacePageId = workspacePage.workspacePageId,
                    viewportCenterDocumentX = 500f,
                    viewportCenterDocumentY = 500f,
                ),
                selectedRectLeft = 0f, selectedRectTop = 0f, selectedRectRight = 10f, selectedRectBottom = 10f,
            )
            val firstPayload = payload.copy(returnTarget = payload.returnTarget.copy(
                viewportCenterDocumentX = 250f,
                viewportCenterDocumentY = 300f,
            ))
            val secondPayload = payload.copy(
                returnTarget = payload.returnTarget.copy(
                    viewportCenterDocumentX = 750f,
                    viewportCenterDocumentY = 700f,
                ),
                selectedRectRight = 1000f,
            )
            listOf(firstPayload, secondPayload).forEach { placement ->
                val latest = repository.loadMathWidgets(noteId)
                val result = upsertMathEmbedWidget(latest, placement, pageRect, pageRect)
                repository.saveMathWidgets(noteId, result.widgets)
            }

            // The same retained page was loaded before the imports. A plain aggregate read still
            // sees the old cache; the math refresh must publish the newly imported embeds.
            assertTrue(session.loadPagesForAggregate(setOf(page.pageId)).single().mathWidgets.isEmpty())
            assertEquals(2, session.refreshMathWidgets(setOf(page.pageId)).single().mathWidgets.size)
            assertEquals(2, session.loadPagesForAggregate(setOf(page.pageId)).single().mathWidgets.size)
            val materialized = session.updateDemand(demand)
            val loaded = materialized.readyPages.single().mathWidgets
            assertEquals(2, loaded.size)
            assertTrue(loaded.all { it.geoObjects.geometryOnly() == listOf(point) && !it.embedSourceMissing })
            assertTrue(loaded[0].id != loaded[1].id)
            assertTrue(loaded.all { it.isRenderableOnMainNote() })
            assertFalse(RectF.intersects(loaded[0].bounds, loaded[1].bounds))
            assertTrue(loaded[0].contentViewport != loaded[1].contentViewport)
            val canvasState = CanvasDocumentState()
            canvasState.applyMaterialization(materialized)
            assertEquals(listOf(point), canvasState.currentMainNoteMathWidgets()[0].geoObjects.geometryOnly())
            assertEquals(listOf(point), canvasState.currentMainNoteMathWidgets()[1].geoObjects.geometryOnly())
            val addedPoint = GeoObject.Point(4.0, 5.0)
            repository.saveMathWorkspaceWidgets(
                noteId, workspacePage.workspaceId, workspacePage.workspacePageId,
                listOf(MathWidget(id = 101L, geoObjects = listOf(point, addedPoint), storageRole = MathWidgetStorageRole.WORKSPACE)),
            )
            assertTrue(session.loadPagesForAggregate(setOf(page.pageId)).single().mathWidgets.all {
                it.geoObjects.geometryOnly() == listOf(point)
            })
            val afterSourceEdit = session.refreshMathWidgets(setOf(page.pageId)).single().mathWidgets
            assertEquals(2, afterSourceEdit.size)
            assertTrue(afterSourceEdit.all { it.geoObjects.geometryOnly() == listOf(point, addedPoint) && !it.embedSourceMissing })
            assertTrue(session.updateDemand(demand).readyPages.single().mathWidgets.all {
                it.geoObjects.geometryOnly() == listOf(point, addedPoint)
            })
            assertEquals(1, repository.loadMathWorkspaceWidgets(noteId, workspacePage.workspaceId, workspacePage.workspacePageId).size)
        } finally {
            session.close()
        }
    }
    private fun List<GeoObject>.geometryOnly() = map { shape ->
        when (shape) {
            is GeoObject.Point -> shape.copy(metadata = null)
            is GeoObject.LineSegment -> shape.copy(metadata = null)
            is GeoObject.Circle -> shape.copy(metadata = null)
            is GeoObject.FunctionGraph -> shape.copy(metadata = null)
            is GeoObject.Curve -> shape.copy(metadata = null)
        }
    }

}
