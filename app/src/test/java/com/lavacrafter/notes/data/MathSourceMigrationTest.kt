// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.RectF
import com.lavacrafter.notes.data.math.*
import com.lavacrafter.notes.math.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class MathSourceMigrationTest {
    private val proto = ProtoBuf
    private fun MathWidgetData.metadata() = toMathWidget().geoObjects.map { requireNotNull(it.metadata) }
    private fun widget(id: Long = 42) = MathWidget(id = id, bounds = RectF(0f, 0f, 200f, 200f),
        storageRole = MathWidgetStorageRole.WORKSPACE, workspaceId = 1, workspacePageId = 1,
        geoObjects = listOf(GeoObject.Point(1.0 / 3, 9007199254740992.0), GeoObject.FunctionGraph("1/3+1/6", rawInput = "1/3 + 1/6")))
    private fun bytes(snapshot: MathSnapshot, unknown: Boolean = false): ByteArray {
        val protobuf = proto.encodeToByteArray(MathSnapshot.serializer(), snapshot) +
            if (unknown) byteArrayOf(0xf8.toByte(), 0x07, 0x2a) else byteArrayOf()
        return ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(protobuf) } }.toByteArray()
    }
    private fun <T> fixture(action: (File, MathSourceSnapshotStore) -> T): T {
        val root = Files.createTempDirectory("math-source-migration-").toFile()
        try { return action(File(root, "math_snapshot.bin"), MathSourceSnapshotStore(proto)) }
        finally { root.deleteRecursively() }
    }

    @Test fun v7ReadIsNonDestructiveAndFirstSaveRetainsAllOriginalBytesIncludingUnknownFields() = fixture { file, store ->
        val original = bytes(MathSnapshot(version = 7, widgets = listOf(widget().toSnapshot())), unknown = true)
        file.writeBytes(original)
        val first = store.read(file)!!
        assertEquals(9, first.version)
        assertEquals(0L, first.sourceRevision)
        assertArrayEquals(original, file.readBytes())
        assertFalse(File(file.path + ".v7-original").exists())
        val metadata = first.widgets.single().metadata()
        assertEquals(2, metadata.map { it.id }.distinct().size)
        assertTrue(metadata.all { it.approximateCoordinates })
        assertEquals("1/3 + 1/6", metadata[1].rawInputs["expression"])
        assertNull(metadata[0].calculationJson)
        assertEquals(first, MathSourceSnapshotStore(proto).read(file))
        store.write(file, first)
        val second = store.read(file)!!
        assertEquals(first.sourceId, second.sourceId)
        assertEquals(metadata, second.widgets.single().metadata())
        assertEquals(1L, second.sourceRevision)
        val point = second.widgets.single().toMathWidget().geoObjects[0] as GeoObject.Point
        assertEquals(1.0 / 3.0, point.x, 0.0)
        assertEquals(9007199254740992.0, point.y, 0.0)
        assertArrayEquals(original, File(file.path + ".v7-original").readBytes())
        store.write(file, second)
        assertArrayEquals(original, File(file.path + ".v7-original").readBytes())
    }

    @Test fun exactCacheAndRawInputSurviveRevisionAndReopenButChangedInputDropsOldCache() = fixture { file, store ->
        val raw = "1/3 + 1/6"
        val calculation = MathCalculation(0, MathCalculation.hash(raw), "test-core", MathCalculationStatus.EXACT,
            MathValueNode(MathValueKind.RATIONAL, "1", "2"), "0.5", 53)
        val metadata = listOf(MathObjectMetadata(UUID.randomUUID().toString()),
            MathObjectMetadata(UUID.randomUUID().toString(), rawInputs = mapOf("expression" to raw), calculationJson = calculation.json().toString()))
        store.write(file, MathSnapshot(widgets = listOf(widget().let { original -> original.copy(geoObjects = listOf(
            (original.geoObjects[0] as GeoObject.Point).copy(metadata = metadata[0]),
            (original.geoObjects[1] as GeoObject.FunctionGraph).copy(metadata = metadata[1]))) }.toSnapshot())))
        var saved = store.read(file)!!
        assertEquals(1L, saved.widgets.single().metadata()[1].calculationFor(raw)!!.revision)
        assertEquals("1/2", saved.widgets.single().metadata()[1].calculationFor(raw)!!.value!!.plainText())
        val runtime = saved.widgets.single().toMathWidget()
        assertEquals(raw, (runtime.geoObjects[1] as GeoObject.FunctionGraph).rawInput)
        val changed = runtime.copy(geoObjects = listOf(runtime.geoObjects[0], (runtime.geoObjects[1] as GeoObject.FunctionGraph).copy(expression = "sqrt(8)", rawInput = "sqrt(8)")))
        store.write(file, saved.copy(widgets = listOf(changed.toSnapshot())))
        saved = store.read(file)!!
        assertEquals(metadata.map { it.id }, saved.widgets.single().metadata().map { it.id })
        assertNull(saved.widgets.single().metadata()[1].calculationJson)
        assertEquals("sqrt(8)", saved.widgets.single().metadata()[1].rawInputs["expression"])
    }

    @Test fun derivedExactValuesAndRecipesSurviveReopenWithoutCountingAsUserContent() = fixture { file, store ->
        val half = MathCalculation(0, "b".repeat(64), "test-core", MathCalculationStatus.EXACT, MathValueNode(MathValueKind.RATIONAL, "1", "3"), "0.3333333333333333", 53)
        val recipe = MathExactRecipe("MIDPOINT", listOf(0.0, 0.0, 2.0 / 3, 0.0), listOf("x", "y"))
        val point = (widget().geoObjects[0] as GeoObject.Point).copy(metadata = MathObjectMetadata(UUID.randomUUID().toString(),
            derivedValues = mapOf("x" to MathDerivedValue.of(1.0 / 3, half)), exactRecipes = listOf(recipe)))
        val original = widget().copy(geoObjects = listOf(point, widget().geoObjects[1]))
        store.write(file, MathSnapshot(widgets = listOf(original.toSnapshot())))
        val saved = store.read(file)!!
        val reopened = saved.widgets.single().toMathWidget().geoObjects[0]
        assertEquals(listOf(recipe), reopened.metadata!!.exactRecipes)
        assertEquals("1/3", reopened.exactValue("x")!!.value!!.plainText())
        // Only the cache differs: user content is identical, so filling it in is not an edit.
        val withoutCache = saved.copy(widgets = listOf(saved.widgets.single().toMathWidget().let { widget -> widget.copy(geoObjects = listOf(
            (widget.geoObjects[0] as GeoObject.Point).let { it.copy(metadata = it.metadata!!.copy(derivedValues = emptyMap())) }, widget.geoObjects[1])) }.toSnapshot()))
        assertEquals(store.userContent(saved), store.userContent(withoutCache))
        // A moved point keeps the stored value but no longer shows it.
        assertNull((reopened as GeoObject.Point).copy(x = 0.5).exactValue("x"))
    }

    @Test fun v8ReadPreservesOriginalBytesAndSourceIdentityUntilV9Save() = fixture { file, store ->
        val id = UUID.randomUUID().toString()
        val original = bytes(MathSnapshot(version = 8, sourceId = id, sourceRevision = 7,
            widgets = listOf(widget().toSnapshot())), unknown = true)
        file.writeBytes(original)
        val upgraded = store.read(file)!!
        assertEquals(9, upgraded.version); assertEquals(id, upgraded.sourceId)
        assertArrayEquals(original, file.readBytes())
        store.write(file, upgraded)
        val saved = store.read(file)!!
        assertEquals(8L, saved.sourceRevision); assertEquals(id, saved.sourceId)
        assertArrayEquals(original, File(file.path + ".v8-original").readBytes())
        assertEquals(upgraded.widgets.single().metadata(), saved.widgets.single().metadata())
        assertFalse(File(file.path + ".v7-original").exists())
    }

    @Test fun scalarInputsKeepRawExactCacheAndInvalidateProjectionsWithoutLosingObjectIdentity() = fixture { file, store ->
        val raw = "1/3+1/6"
        val calculation = MathCalculation(0, MathCalculation.hash(raw), "fixture-core", MathCalculationStatus.EXACT,
            MathValueNode(MathValueKind.RATIONAL, "1", "2"), "0.5", 53)
        val input = MathScalarInput(raw, .5, calculation.json().toString())
        val metadata = MathObjectMetadata(UUID.randomUUID().toString(), scalarInputs = mapOf("x" to input))
        val request = MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(.5, 2.0), scalarInputs = mapOf("pointX" to input))
        val runtime = MathWidget(id = 45, geoObjects = listOf(GeoObject.Point(.5, 2.0, metadata = metadata)),
            dependency = request.toDependencySpec(41, emptyList()))
        store.write(file, MathSnapshot(widgets = listOf(runtime.toSnapshot())))
        val saved = store.read(file)!!
        val reopened = saved.widgets.single().toMathWidget()
        val point = reopened.geoObjects.single() as GeoObject.Point
        assertEquals(raw, MathPointSettingsDraft.fromWidget(reopened, point).xText)
        assertEquals(1L, point.metadata!!.scalarInputs.getValue("x").calculation()!!.revision)
        assertEquals(raw, MathEditorDraft.fromRequest(reopened.dependency!!.toRequest(null)).pointX)
        val cachedOnly = reopened.copy(dependency = reopened.dependency!!.copy(scalarInputs = mapOf("pointX" to input.copy(calculationJson = "bad"))))
        assertEquals(store.userContent(saved), store.userContent(saved.copy(widgets = listOf(cachedOnly.toSnapshot()))))
        store.write(file, saved.copy(widgets = listOf(reopened.copy(
            geoObjects = listOf(point.copy(x = 3.0)), dependency = reopened.dependency!!.copy(pointX = 3.0)).toSnapshot())))
        val moved = store.read(file)!!.widgets.single().toMathWidget()
        val movedPoint = moved.geoObjects.single() as GeoObject.Point
        assertEquals(metadata.id, movedPoint.metadata!!.id)
        assertEquals("3", movedPoint.metadata!!.scalarInputs.getValue("x").raw)
        assertNull(movedPoint.metadata!!.scalarInputs.getValue("x").calculation())
        assertEquals("3", moved.dependency!!.scalarInputs.getValue("pointX").raw)
    }

    @Test fun malformedCacheCannotEraseOtherwiseValidSource() = fixture { file, store ->
        val original = widget()
        val changed = original.copy(geoObjects = listOf(original.geoObjects[0],
            (original.geoObjects[1] as GeoObject.FunctionGraph).copy(metadata = MathObjectMetadata(UUID.randomUUID().toString(), calculationJson = "not-json"))))
        store.write(file, MathSnapshot(widgets = listOf(changed.toSnapshot())))
        val restored = store.read(file)!!.widgets.single().toMathWidget().geoObjects
        assertEquals((changed.geoObjects[0] as GeoObject.Point).x, (restored[0] as GeoObject.Point).x, 0.0)
        assertEquals((changed.geoObjects[1] as GeoObject.FunctionGraph).expression, (restored[1] as GeoObject.FunctionGraph).expression)
        assertNull(store.read(file)!!.widgets.single().metadata()[1].calculationJson)
    }

    @Test fun invalidAndUnsupportedSourceCannotPublishMigration() = fixture { file, store ->
        for (original in listOf(byteArrayOf(1, 2, 3), bytes(MathSnapshot(version = 99)))) {
            file.writeBytes(original)
            assertThrows(IOException::class.java) { store.read(file) }
            assertThrows(IOException::class.java) { store.write(file, MathSnapshot()) }
            assertArrayEquals(original, file.readBytes())
            assertFalse(File(file.path + ".v7-original").exists())
        }
    }

    /** A source from a newer app is refused, never quarantined and deleted (a downgrade must not lose it). */
    @Test fun aSourceFromANewerAppIsRefusedAndKeptWhileAnUndecodableOneIsSetAside() {
        val root = Files.createTempDirectory("math-source-newer-").toFile()
        try {
            val file = File(root, "math_snapshot.bin")
            val setAside = mutableListOf<String>()
            val store = MathSourceSnapshotStore(proto) { _, detail -> setAside += detail }
            val newer = bytes(MathSnapshot(version = READABLE_MATH_SNAPSHOT_VERSIONS.max() + 1))
            file.writeBytes(newer)
            assertThrows(IOException::class.java) { store.read(file) }
            assertThrows(IOException::class.java) { store.write(file, MathSnapshot()) }
            assertArrayEquals(newer, file.readBytes())
            assertTrue(setAside.isEmpty())
            file.writeBytes(byteArrayOf(1, 2, 3))
            assertNull(store.read(file))
            assertEquals(1, setAside.size)
            assertFalse(file.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun conflictingArchivePreventsPublicationAndNeverOverwritesTheOriginal() = fixture { file, store ->
        val original = bytes(MathSnapshot(version = 7, widgets = listOf(widget().toSnapshot())))
        file.writeBytes(original)
        File(file.path + ".v7-original").writeText("another original")
        assertThrows(IOException::class.java) { store.write(file, store.read(file)!!) }
        assertArrayEquals(original, file.readBytes())
        assertEquals("another original", File(file.path + ".v7-original").readText())
    }

    @Test fun widgetRepairsAndObjectMappingsAreDeterministicAcrossIndependentReads() = fixture { file, store ->
        file.writeBytes(bytes(MathSnapshot(version = 7, widgets = listOf(widget(0).toSnapshot(), widget(0).toSnapshot()))))
        val first = store.read(file)!!
        val second = MathSourceSnapshotStore(proto).read(file)!!
        assertEquals(first, second)
        assertEquals(2, first.widgets.map { it.id }.distinct().size)
        assertEquals(4, first.widgets.flatMap { it.metadata() }.map { it.id }.distinct().size)
    }

    @Test fun objectIdentityAndCacheFollowObjectsWhenTheyAreReorderedOrRemoved() = fixture { file, store ->
        store.write(file, MathSnapshot(widgets = listOf(widget().toSnapshot())))
        val snapshot = store.read(file)!!
        val original = snapshot.widgets.single().toMathWidget()
        val graphId = original.geoObjects[1].metadata!!.id
        val reordered = original.copy(geoObjects = original.geoObjects.reversed())
        store.write(file, snapshot.copy(widgets = listOf(reordered.toSnapshot())))
        val reorderedSnapshot = store.read(file)!!
        assertEquals(graphId, reorderedSnapshot.widgets.single().toMathWidget().geoObjects[0].metadata!!.id)
        val graphOnly = reordered.copy(geoObjects = reordered.geoObjects.take(1))
        store.write(file, reorderedSnapshot.copy(widgets = listOf(graphOnly.toSnapshot())))
        assertEquals(graphId, store.read(file)!!.widgets.single().toMathWidget().geoObjects.single().metadata!!.id)
    }

    @Test fun independentWidgetCopiesGetNewObjectIdsEvenIfInsertedBeforeTheOriginal() = fixture { file, store ->
        store.write(file, MathSnapshot(widgets = listOf(widget().toSnapshot())))
        val saved = store.read(file)!!
        val original = saved.widgets.single().toMathWidget()
        val originalIds = original.geoObjects.map { it.metadata!!.id }
        val copied = original.copy(id = 99)
        store.write(file, saved.copy(widgets = listOf(copied.toSnapshot(), original.toSnapshot())))
        val restored = store.read(file)!!.widgets.map { it.toMathWidget() }
        assertEquals(originalIds, restored.single { it.id == 42L }.geoObjects.map { it.metadata!!.id })
        assertTrue(restored.single { it.id == 99L }.geoObjects.none { it.metadata!!.id in originalIds })
    }

    /** Review: two objects claiming one identity (not yet stamped with a widget) failed every save of the page. */
    @Test fun twoObjectsClaimingOneIdentityAreSavedWithTwo() = fixture { file, store ->
        val claimed = com.lavacrafter.notes.math.MathObjectMetadata(java.util.UUID.randomUUID().toString())
        val point = GeoObject.Point(1.0, 2.0, metadata = claimed)
        val first = widget(42).copy(geoObjects = listOf(point))
        val second = widget(43).copy(geoObjects = listOf(point.copy(x = -2.0, y = 1.0)))
        store.write(file, MathSnapshot(widgets = listOf(first.toSnapshot(), second.toSnapshot())))
        val saved = store.read(file)!!.widgets.associate { it.id to it.metadata().single().id }
        assertEquals(claimed.id, saved[42L])
        assertNotEquals(claimed.id, saved[43L])
    }

    /** A page saved before its note has a math source (no math_snapshot.bin) is written, not refused. */
    @Test fun aPageSavesWhenTheNoteHasNoMathSourceYet() {
        val root = Files.createTempDirectory("math-source-missing-").toFile()
        try {
            val context = RuntimeEnvironment.getApplication()
            val store = SharedNoteContentStore(context, NoteContentFileStore(context, root), proto)
            val changed = mutableListOf<Boolean>()
            store.writeWorkspacePageWidgets(1, DEFAULT_MATH_WORKSPACE_ID, DEFAULT_MATH_WORKSPACE_PAGE_ID, listOf(widget())) { changed += it }
            assertEquals(listOf(true), changed)
            assertEquals(listOf(42L), store.readMathWorkspaceWidgets(1).map { it.id })
        } finally { root.deleteRecursively() }
    }

    @Test fun unchangedUserGeometryDoesNotBecomeAnEditWhenSourceMetadataIsInitialized() {
        val root = Files.createTempDirectory("math-source-changes-").toFile()
        try {
            val context = RuntimeEnvironment.getApplication()
            val store = SharedNoteContentStore(context, NoteContentFileStore(context, root), proto)
            val page = store.ensureDefaultMathWorkspace(1)
            val original = widget()
            val changed = mutableListOf<Boolean>()
            repeat(2) { store.writeWorkspacePageWidgets(1, page.workspaceId, page.workspacePageId, listOf(original)) { changed += it } }
            assertEquals(listOf(true, false), changed)
        } finally { root.deleteRecursively() }
    }

    @Test fun openingFunctionEditorsPreservesOriginalInputInsteadOfReplacingItWithNormalizedText() {
        val raw = "\\frac{1}{3} + \\frac{1}{6}"
        val widget = createMathFunctionWidget(input = raw,
            preparedInput = ParsedGraphInput("(1)/(3)+(1)/(6)", "x", GraphOrientation.Y_OF_X))
        val graph = widget.geoObjects.single() as GeoObject.FunctionGraph
        assertNotEquals(raw, graph.expression)
        assertEquals(raw, graph.rawInput)
        assertEquals(raw, widget.toMathEditorRequest(null, listOf(widget)).expression)
        assertEquals(raw, MathFunctionSettingsDraft.fromWidget(widget, graph).expressionText)
    }

    @Test fun concurrentPageSavesThroughDifferentStoresCannotLoseAnotherPage() {
        val root = Files.createTempDirectory("math-page-race-").toFile()
        val context = RuntimeEnvironment.getApplication()
        val files = NoteContentFileStore(context, root)
        val first = SharedNoteContentStore(context, files, proto)
        val second = SharedNoteContentStore(context, files, proto)
        val executor = Executors.newFixedThreadPool(2)
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        try {
            val page = first.ensureDefaultMathWorkspace(1)
            val another = first.createMathWorkspacePage(1, page.workspaceId)
            val a = executor.submit {
                first.writeWorkspacePageWidgets(1, page.workspaceId, page.workspacePageId, listOf(widget())) {
                    entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val b = executor.submit { second.writeWorkspacePageWidgets(1, page.workspaceId, another.workspacePageId, listOf(widget(43))) }
            release.countDown(); a.get(5, TimeUnit.SECONDS); b.get(5, TimeUnit.SECONDS)
            assertEquals(setOf(42L, 43L), first.readMathWorkspaceWidgets(1).map { it.id }.toSet())
        } finally { release.countDown(); executor.shutdownNow(); root.deleteRecursively() }
    }

    /**
     * Review H5: a branch embed snapshot (like a page's math.bin) is labelled with the version its content
     * needs, so an older host refuses it instead of misreading it; plain content stays v7, which they read.
     */
    @Test fun branchEmbedSnapshotsAreLabelledWithTheVersionTheirContentNeeds() {
        val context = RuntimeEnvironment.getApplication()
        val fileStore = NoteContentFileStore(context)
        val store = BranchMathEmbedStore(fileStore, proto)
        val noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        fun written(widgets: List<MathWidget>): Int {
            store.writeWidgets(noteId, DEFAULT_NOTE_BRANCH_ID, widgets)
            return RecoverableCompressedSnapshotStore(proto).read(fileStore.branchMathEmbedFile(noteId, DEFAULT_NOTE_BRANCH_ID), MathSnapshot.serializer())
                .let { (it as SnapshotReadResult.Present).value.version }
        }
        try {
            val canvas = widget().copy(storageRole = MathWidgetStorageRole.NOTE_PAGE, workspaceId = null, workspacePageId = null)
            assertEquals(7, written(listOf(canvas)))
            assertEquals(10, written(listOf(canvas.copy(undefinedReason = MathUndefinedReason.NO_RESULT))))
            assertEquals(7, requiredMathWidgetFileVersion(listOf(canvas.toSnapshot())))
            assertEquals(listOf(canvas.copy(undefinedReason = MathUndefinedReason.NO_RESULT)).map { it.undefinedReason },
                store.readWidgets(noteId, DEFAULT_NOTE_BRANCH_ID).map { it.undefinedReason })
        } finally { fileStore.deleteNoteFiles(noteId) }
    }
}
