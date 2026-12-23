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
import com.lavacrafter.notes.data.MathWidgetData
import com.lavacrafter.notes.data.MathWorkspaceData
import com.lavacrafter.notes.data.MathWorkspacePageData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.PageStoreReadPage
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.READABLE_MATH_SNAPSHOT_VERSIONS
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.FUNCTION_TANGENT_SLOPE_KEY
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathCurveKind
import com.lavacrafter.notes.math.MathDerivedValue
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathExactRecipe
import com.lavacrafter.notes.math.MathObjectMetadata
import com.lavacrafter.notes.math.MathPagePlacement
import com.lavacrafter.notes.math.MathScalarInput
import com.lavacrafter.notes.math.MathSolutionInfo
import com.lavacrafter.notes.math.MathSolutionStatus
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetDependencySpec
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.exactValue
import com.lavacrafter.notes.math.isFunctionTangent
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.sync.note.NoteMathObject
import com.lavacrafter.notes.sync.note.NoteObjectCodec
import com.lavacrafter.notes.sync.note.NoteObjectFormatException
import com.lavacrafter.notes.sync.note.PageElement
import com.lavacrafter.notes.sync.note.StrokeColumns
import java.io.File
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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
        pagePlacement = MathPagePlacement(0f, 0f, RectF(1f, 2f, 30f, 40f)),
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
    private val strokes = listOf(stroke(8), stroke(2, tilt = 0.3f), stroke(5))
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
        val point = point.copy(metadata = metadata.copy(solution = null))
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

    private fun exact(raw: String, value: Long, revision: Long = 3) =
        MathCalculation(revision, MathCalculation.hash(raw), "test", MathCalculationStatus.EXACT, MathValueNode(MathValueKind.INTEGER, "$value"))

    private fun sent(widget: MathWidget): GeoObject {
        val sent = PageStoreReadPage(1, "main", page, emptyList(), listOf(widget), emptyList()).toPageObject()
        val received = NoteObjectCodec.decodePage(NoteObjectCodec.encode(sent)).toPageContent(4, 0)
        assertEquals(sent, PageStoreReadPage(2, "main", page, emptyList(), received.math, emptyList()).toPageObject())
        return received.math.single().geoObjects.single()
    }

    /** Loading computes none of these, so a device that lacked them would show less than the one they come from. */
    @Test
    fun exactValuesThatLoadingDoesNotComputeAreContent() {
        fun typed(revision: Long) = GeoObject.Point(x = 1.0, y = 2.0, metadata = MathObjectMetadata(UUID(1, 1).toString(),
            scalarInputs = mapOf("x" to MathScalarInput("2/2", 1.0, exact("2/2", 1, revision).json().toString()))))
        assertEquals(exact("2/2", 1, revision = 0), sent(widget(6, typed(3))).exactValue("x"))
        assertArrayEquals("the revision is the device's own", math(widget(6, typed(3))).single(), math(widget(6, typed(8))).single())

        fun tangent(values: Map<String, MathDerivedValue>) =
            GeoObject.LineSegment(1.0, 1.0, 2.0, 3.0, metadata = MathObjectMetadata(UUID(1, 2).toString(), derivedValues = values))
        val slope = FUNCTION_TANGENT_SLOPE_KEY to MathDerivedValue.of(2.0, exact("slope", 2))
        val length = "length" to MathDerivedValue.of(5.0, exact("length", 5))
        val line = sent(widget(6, tangent(mapOf(slope, length, "startX" to MathDerivedValue.of(1.0, exact("x", 1)))))) as GeoObject.LineSegment
        assertTrue(line.isFunctionTangent)
        assertEquals(setOf(FUNCTION_TANGENT_SLOPE_KEY, "startX"), line.metadata!!.derivedValues.keys)
        assertEquals(exact("slope", 2, revision = 0), line.metadata!!.derivedValues.getValue(FUNCTION_TANGENT_SLOPE_KEY).calculationFor(2.0))
        val approximate = sent(widget(6, tangent(mapOf(FUNCTION_TANGENT_SLOPE_KEY to MathDerivedValue(7.0, ""))))) as GeoObject.LineSegment
        assertTrue(approximate.isFunctionTangent)
        assertTrue(!(sent(widget(6, tangent(mapOf(length)))) as GeoObject.LineSegment).isFunctionTangent)

        val solution = MathSolutionInfo(MathSolutionStatus.COMPLETE, count = 2, excludedJson = listOf(exact("0", 0).json().toString()))
        val zero = sent(widget(6, GeoObject.Point(x = 1.0, y = 0.0, metadata = MathObjectMetadata(UUID(1, 3).toString(),
            derivedValues = mapOf("x" to MathDerivedValue.of(1.0, exact("x", 1))), solution = solution))))
        assertEquals(exact("x", 1, revision = 0), zero.exactValue("x"))
        assertEquals(listOf(exact("0", 0, revision = 0)), zero.metadata!!.solution!!.excluded)
        assertEquals(2, zero.metadata!!.solution!!.count)
    }

    /** The first exact value gives a shape metadata, with another ID on every device. */
    @Test
    fun anObjectIdAloneIsNotContentOnAPage() {
        val line = GeoObject.LineSegment(0.0, 0.0, 3.0, 4.0)
        fun computed(id: Long) = line.copy(metadata = MathObjectMetadata(UUID(2, id).toString(),
            derivedValues = mapOf("length" to MathDerivedValue.of(5.0, exact("length", 5)))))
        val expected = math(widget(6, line)).single()
        for (id in 1L..2L) assertArrayEquals(expected, math(widget(6, computed(id))).single())
        assertNull(sent(widget(6, computed(1))).metadata)
    }

    @Test
    fun exactCoordinatesFromARecipeAreNotContent() {
        val solution = MathSolutionInfo(MathSolutionStatus.COMPLETE)
        val mirrored = GeoObject.Point(x = -1.0, y = 0.0, metadata = MathObjectMetadata(UUID(3, 1).toString(), solution = solution,
            exactRecipes = listOf(MathExactRecipe("MIRROR_LINE", listOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0), listOf("x", "y")))))
        val computed = mirrored.copy(metadata = mirrored.metadata!!.copy(derivedValues = mapOf(
            "x" to MathDerivedValue.of(-1.0, exact("x", -1)), "y" to MathDerivedValue.of(0.0, exact("y", 0)))))
        assertArrayEquals(math(widget(6, mirrored)).single(), math(widget(6, computed)).single())
    }

    @Test
    fun aVerticalFunctionTangentKeepsItsExactPoint() {
        fun tangent(vararg values: Pair<String, MathDerivedValue>) = GeoObject.LineSegment(1.0, 2.0, 1.0, 3.0,
            metadata = MathObjectMetadata(UUID(4, 1).toString(), derivedValues = mapOf(*values, FUNCTION_TANGENT_SLOPE_KEY to MathDerivedValue(Double.NaN, ""))))
        val x = "startX" to MathDerivedValue.of(1.0, exact("x", 1))
        val y = "startY" to MathDerivedValue.of(2.0, exact("y", 2))
        val line = sent(widget(6, tangent(x, y))) as GeoObject.LineSegment
        assertTrue(line.isFunctionTangent)
        assertEquals(exact("x", 1, revision = 0), line.exactValue("startX"))
        assertEquals(exact("y", 2, revision = 0), line.exactValue("startY"))
        // Loading finds a typed position again, so alone it is not content.
        assertArrayEquals(math(widget(6, tangent())).single(), math(widget(6, tangent(y))).single())
    }

    @Test
    fun strokesInDocumentCoordinatesAreNotSent() {
        val old = PageStoreReadPage(1, "main", page, listOf(stroke(1, StrokeCoordinateSpace.DocumentGlobal)), emptyList(), emptyList())
        assertThrows(IllegalArgumentException::class.java) { old.toPageObject() }
    }

    /** Stored, it would encode to other bytes and go back to the device it came from as a change. */
    @Test
    fun mathThatIsNotCanonicalIsRefused() {
        val sent = PageStoreReadPage(1, "main", page, emptyList(), listOf(widget(6, point)), emptyList()).toPageObject()
        val payload = sent.math.single().payload
        sent.toPageContent(4, 0)
        val data = ProtoBuf.decodeFromByteArray(MathWidgetData.serializer(), payload)
        val unknownField = byteArrayOf(0xF8.toByte(), 0x7F, 1)
        for (other in listOf(payload + unknownField, ProtoBuf.encodeToByteArray(MathWidgetData.serializer(), data.copy(id = 6)), byteArrayOf(1))) {
            assertThrows(NoteObjectFormatException::class.java) { sent.copy(math = listOf(PageElement(6, other))).toPageContent(4, 0) }
        }

        val workspace = noteMathObject(MathSnapshot(sourceId = UUID.randomUUID().toString(), workspaces = listOf(MathWorkspaceData(2, "Second", 1, 2, 0))))!!
        val snapshot = workspace.toMathSnapshot()
        assertThrows(NoteObjectFormatException::class.java) { NoteMathObject(payload = workspace.payload + unknownField).toMathSnapshot() }
        val dated = snapshot.copy(workspaces = snapshot.workspaces.map { it.copy(createdAt = 5) })
        assertThrows(NoteObjectFormatException::class.java) { NoteMathObject(payload = ProtoBuf.encodeToByteArray(MathSnapshot.serializer(), dated)).toMathSnapshot() }
    }

    /** The codec takes these: they are in the canonical encoding. */
    @Test
    fun valuesThatCannotBeStoredAreRefused() {
        val sent = PageStoreReadPage(1, "main", page, listOf(stroke(1)), listOf(widget(6, point)), images).toPageObject()
        val style = NoteObjectCodec.decodeStroke(sent.strokes.single().payload).let { it.copy(style = it.style.copy(maxPressure = 0f)) }
        val payload = sent.math.single().payload
        var refused = 0
        for (other in listOf(
            sent.copy(meta = sent.meta.copy(width = 0f)),
            sent.copy(strokes = listOf(PageElement(1L shl 40, sent.strokes.single().payload))),
            sent.copy(strokes = listOf(PageElement(1, NoteObjectCodec.encode(style)))),
        )) {
            val received = NoteObjectCodec.decodePage(NoteObjectCodec.encode(other))
            assertThrows(NoteObjectFormatException::class.java) { received.toPageContent(4, 0) }
        }
        for (length in 1 until payload.size) {
            // Cut between two optional fields it is a widget too; whatever is refused is refused like this.
            try { sent.copy(math = listOf(PageElement(6, payload.copyOf(length)))).toPageContent(4, 0) } catch (expected: NoteObjectFormatException) { refused++ }
        }
        assertTrue(refused > payload.size / 2)
        val meta = noteMetaObject(NotePageDefaults(), emptyList())
        assertThrows(NoteObjectFormatException::class.java) { meta.copy(defaultHeight = 0f).toPageDefaults() }
    }

    @Test
    fun mathWithoutAPlaceOnItsPageIsNotSent() {
        assertThrows(IllegalArgumentException::class.java) { math(widget(6, point).copy(pagePlacement = null)) }
    }

    @Test
    fun theMathPageSavedLastDoesNotMatter() {
        fun on(id: Long, mathPage: Long) = widget(id, curve).copy(storageRole = MathWidgetStorageRole.WORKSPACE, notePageId = null, pageIndex = 0, workspaceId = 1, workspacePageId = mathPage).toSnapshot()
        fun encoded(vararg widgets: MathWidgetData) =
            NoteObjectCodec.encode(noteMathObject(MathSnapshot(sourceId = UUID.randomUUID().toString(), widgets = widgets.toList()))!!).toList()
        val stored = encoded(on(5, 1), on(3, 1), on(4, 2))
        assertEquals(stored, encoded(on(4, 2), on(5, 1), on(3, 1)))
        assertNotEquals("the order within a page is content", stored, encoded(on(3, 1), on(5, 1), on(4, 2)))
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
