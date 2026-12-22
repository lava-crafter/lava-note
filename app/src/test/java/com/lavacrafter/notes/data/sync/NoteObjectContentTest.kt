// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.sync

import android.graphics.RectF
import androidx.ink.strokes.StrokeInput
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.MathSourceSnapshotStore
import com.lavacrafter.notes.data.MathWorkspaceData
import com.lavacrafter.notes.data.MathWorkspacePageData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.PageStoreReadPage
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.READABLE_MATH_SNAPSHOT_VERSIONS
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathCurveKind
import com.lavacrafter.notes.math.MathDerivedValue
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathExactRecipe
import com.lavacrafter.notes.math.MathObjectMetadata
import com.lavacrafter.notes.math.MathScalarInput
import com.lavacrafter.notes.math.MathSolutionInfo
import com.lavacrafter.notes.math.MathSolutionStatus
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetDependencySpec
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.sync.note.NoteObjectCodec
import com.lavacrafter.notes.sync.note.StrokeColumns
import java.io.File
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Content written into another note must encode to the bytes it came from, or two devices would never agree. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteObjectContentTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val metadata = MathObjectMetadata(
        id = UUID.randomUUID().toString(), rawInputs = mapOf("y" to "2", "x" to "1"), calculationJson = "{}",
        sourceId = UUID.randomUUID().toString(), widgetId = 5, scalarInputs = mapOf("y" to MathScalarInput("2", 2.0, "{}"), "x" to MathScalarInput("1", 1.0)),
        derivedValues = mapOf("x" to MathDerivedValue(1.0, "{}")), exactRecipes = listOf(MathExactRecipe("line", listOf(1.0), listOf("x"))),
        solution = MathSolutionInfo(MathSolutionStatus.COMPLETE),
    )
    private val point = GeoObject.Point(x = 1.0, y = 2.0, metadata = metadata)
    private val curve = GeoObject.Curve(rawInput = "x^2+y^2=1", kind = MathCurveKind.entries.first(), parameterStart = MathScalarInput("0", 0.0, "{}"), parameterEnd = MathScalarInput("1", 1.0, "{}"))
    private val dependency = MathWidgetDependencySpec(3, MathEditorOperation.entries.first(), 1.0, 2.0, scalarInputs = mapOf("b" to MathScalarInput("2", 2.0, "{}"), "a" to MathScalarInput("1", 1.0)))

    private fun widget(id: Long, vararg shapes: GeoObject) = MathWidget(
        id = id, geoObjects = shapes.toList(), bounds = RectF(1f, 2f, 30f, 40f), storageRole = MathWidgetStorageRole.NOTE_PAGE,
        notePageId = 4, pageIndex = 1, dependency = dependency, rotationDegrees = 15f,
    )
    private val embed = widget(9, point).copy(
        storageRole = MathWidgetStorageRole.EMBED, interactionMode = MathWidgetInteractionMode.EMBED, contentViewport = RectF(0f, 0f, 5f, 5f),
        workspaceId = 1, workspacePageId = 1, embedSourceWidgetIds = listOf(7), embedSourceWorkspacePageIndex = 0, dependency = null,
    )

    private val page = PageContentData(
        pageId = 4, pageIndex = 0, pageKind = NotePageKind.PDF, pageSize = PageSizeData(595f, 842f),
        background = PageBackgroundData(PageBackgroundKind.PDF_PAGE, params = mapOf("b" to "2", "a" to "1"), assetPath = "pdf/a.pdf", pdfSourcePageIndex = 0, pdfSourceWidth = 595f, pdfSourceHeight = 842f, pdfSourceMetricsVersion = 1),
        createdAt = 1000, updatedAt = 2000,
    )

    private fun stroke(id: Int, space: StrokeCoordinateSpace = StrokeCoordinateSpace.PageLocal, tilt: Float = StrokeInput.NO_TILT) = StrokeData(
        id = id, points = listOf(PointData(-0f, 1.5f, 0.5f, 10, tilt), PointData(3f, 4f, 1f, 18)), color = -1, width = 4f, toolType = 1,
        pageIndex = 0, pageId = 4, coordinateSpace = space,
    )
    private val strokes = listOf(stroke(8), stroke(2, tilt = 0.3f), stroke(5, StrokeCoordinateSpace.DocumentGlobal))
    private val images = listOf(ImageObjectData(2, 0, 4, "images/a.png", 1f, 2f, 3f, 4f, 30, 40, 90f, ImageCropRect(0.1f, 0f, 1f, 0.9f)), ImageObjectData(1, 0, 4, "images/b.png", 1f, 2f, 3f, 4f))

    private fun read(store: BranchPageStore, noteId: Long, pageId: Long) =
        store.readPageForScan(noteId, "main", store.readScanState(noteId, "main", 0L), pageId).toPageObject()

    @Test
    fun aPageWrittenIntoAnotherNoteEncodesToTheSameBytes() {
        val store = BranchPageStore(NoteContentFileStore(RuntimeEnvironment.getApplication(), folder.newFolder("notes")), StrokeManager(), ProtoBuf)
        store.replaceContent(1, "main", listOf(page), strokes, images, listOf(widget(6, point, curve), embed, widget(3)), 0)
        val sent = read(store, 1, 4)
        val bytes = NoteObjectCodec.encode(sent)
        assertEquals(listOf(8L, 2L, 5L), sent.strokes.map { it.id })
        assertEquals(listOf(6L, 9L, 3L), sent.math.map { it.id })

        // The same page ID, now the second page of a note, as the other device holds it.
        val first = PageContentData(pageId = 1, pageIndex = 0, createdAt = 5)
        val received = NoteObjectCodec.decodePage(bytes).toPageContent(pageId = 4, pageIndex = 1)
        store.replaceContent(2, "main", listOf(first, received.page), received.strokes, received.images, received.math, 0)
        assertArrayEquals(bytes, NoteObjectCodec.encode(read(store, 2, 4)))
    }

    private fun math(vararg widgets: MathWidget, page: PageContentData = this.page): List<ByteArray> =
        PageStoreReadPage(1, "main", page, emptyList(), widgets.toList(), emptyList()).toPageObject().math.map { it.payload }

    @Test
    fun whatIsComputedAgainOrCopiedIsNotContent() {
        val expected = math(widget(6, point), embed)
        val recomputed = point.copy(metadata = metadata.copy(
            calculationJson = null, sourceId = "", widgetId = 0, derivedValues = emptyMap(), solution = null,
            rawInputs = mapOf("x" to "1", "y" to "2"), scalarInputs = mapOf("x" to MathScalarInput("1", 1.0), "y" to MathScalarInput("2", 2.0)),
        ))
        val resolved = embed.copy(geoObjects = listOf(curve), embedSourceWidgetIds = emptyList(), backgroundColor = 0)
        val actual = math(widget(6, recomputed).copy(notePageId = 70, pageIndex = 8), resolved)
        expected.zip(actual).forEach { (a, b) -> assertArrayEquals(a, b) }

        val edited = math(widget(6, point.copy(x = 3.0)), embed.copy(contentViewport = RectF(0f, 0f, 6f, 5f)))
        expected.zip(edited).forEach { (a, b) -> assertNotEquals(a.toList(), b.toList()) }
    }

    @Test
    fun aMathWorkspaceWrittenIntoAnotherNoteEncodesToTheSameBytes() {
        fun source(name: String) = File(folder.root, "$name.bin") to MathSourceSnapshotStore(ProtoBuf)
        val workspaceWidget = widget(6, point, curve).copy(storageRole = MathWidgetStorageRole.WORKSPACE, notePageId = null, pageIndex = 0, workspaceId = 2, workspacePageId = 3)
        val snapshot = MathSnapshot(
            sourceId = UUID.randomUUID().toString(), widgets = listOf(workspaceWidget.toSnapshot()),
            workspaces = listOf(MathWorkspaceData(2, "Second", 1, 2, 0, lastOpenedWorkspacePageId = 3)),
            workspacePages = listOf(MathWorkspacePageData(3, 2, 0, createdAt = 1, updatedAt = 2)), nextWorkspaceId = 3, nextWorkspacePageId = 4,
        )
        val (firstFile, first) = source("first")
        first.write(firstFile, snapshot)
        val bytes = NoteObjectCodec.encode(noteMathObject(first.read(firstFile))!!)
        val (secondFile, second) = source("second")
        second.write(secondFile, NoteObjectCodec.decodeNoteMath(bytes).toMathSnapshot().copy(sourceId = UUID.randomUUID().toString()))
        assertNotEquals(first.read(firstFile)!!.sourceId, second.read(secondFile)!!.sourceId)
        assertArrayEquals(bytes, NoteObjectCodec.encode(noteMathObject(second.read(secondFile))!!))
        assertNull(noteMathObject(null))
    }

    @Test
    fun repeatedIdsCountOnce() {
        val twice = PageStoreReadPage(1, "main", page, listOf(stroke(1), stroke(1, tilt = 1f)), listOf(widget(1), widget(1, point)), emptyList())
        val once = PageStoreReadPage(1, "main", page, listOf(stroke(1)), listOf(widget(1)), emptyList())
        assertEquals(once.toPageObject(), twice.toPageObject())
    }

    @Test
    fun everyStoredKindHasAnObjectForm() {
        for (kind in PageBackgroundKind.entries) for (pageKind in NotePageKind.entries) {
            val stored = page.copy(pageKind = pageKind, background = page.background.copy(kind = kind))
            val content = NoteObjectCodec.decodePage(NoteObjectCodec.encode(PageStoreReadPage(1, "main", stored, emptyList(), emptyList(), emptyList()).toPageObject())).toPageContent(4, 0).page
            val expected = if (kind == PageBackgroundKind.CORNELL) stored.copy(background = PageBackgroundData()) else stored
            assertEquals(expected.copy(updatedAt = expected.createdAt), content)
        }
    }

    /** A value that changes here needs a new object format: see docs/sync-objects.md, "Versions". */
    @Test
    fun theFormatRestsOnTheseValues() {
        assertEquals(1, NoteObjectCodec.FORMAT)
        assertEquals("a new math file version", 13, READABLE_MATH_SNAPSHOT_VERSIONS.max())
        assertEquals(StrokeColumns.NONE, StrokeInput.NO_TILT)
        assertEquals(StrokeColumns.NONE, StrokeInput.NO_ORIENTATION)
        assertEquals(0f, StrokeInput.NO_STROKE_UNIT_LENGTH)
    }
}
