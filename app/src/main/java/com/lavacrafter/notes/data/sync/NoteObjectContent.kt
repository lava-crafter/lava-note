// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.sync

import android.graphics.Color
import android.util.Log
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.MathWidgetData
import com.lavacrafter.notes.data.MathWorkspaceData
import com.lavacrafter.notes.data.MathWorkspacePageData
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.PageStoreReadPage
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.PreciseMathGeoObjectData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.withLegacyCornellAsBlank
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_PAGE_ID
import com.lavacrafter.notes.math.FUNCTION_TANGENT_SLOPE_KEY
import com.lavacrafter.notes.math.MathDerivedValue
import com.lavacrafter.notes.math.MathObjectMetadata
import com.lavacrafter.notes.math.MathScalarInput
import com.lavacrafter.notes.math.MathSolutionInfo
import com.lavacrafter.notes.math.MathSolutionStatus
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.hasExplicitEmbedSource
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.isWorkspaceWidgetForMathPage
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.model.PressureResponse
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.sync.note.BackgroundKind
import com.lavacrafter.notes.sync.note.BackgroundParam
import com.lavacrafter.notes.sync.note.BranchInfo
import com.lavacrafter.notes.sync.note.ImagePayload
import com.lavacrafter.notes.sync.note.NoteMathObject
import com.lavacrafter.notes.sync.note.NoteMetaObject
import com.lavacrafter.notes.sync.note.NoteObjectCodec
import com.lavacrafter.notes.sync.note.NoteObjectFormatException
import com.lavacrafter.notes.sync.note.PageBackground
import com.lavacrafter.notes.sync.note.PageElement
import com.lavacrafter.notes.sync.note.PageKind
import com.lavacrafter.notes.sync.note.PageListEntry
import com.lavacrafter.notes.sync.note.PageListObject
import com.lavacrafter.notes.sync.note.PageMeta
import com.lavacrafter.notes.sync.note.PageObject
import com.lavacrafter.notes.sync.note.StrokeColumns
import com.lavacrafter.notes.sync.note.StrokePayload
import com.lavacrafter.notes.sync.note.StrokeSpace
import com.lavacrafter.notes.sync.note.StrokeStyle
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

// Between a note as it is stored and its sync objects (docs/sync-objects.md). None of this reads a
// file or needs the note's lock.

private const val TAG = "NoteObjects"

private val proto = ProtoBuf

internal fun PageStoreReadPage.toPageObject(): PageObject = PageObject(
    meta = page.toPageMeta(),
    strokes = strokes.firstOfEachId("stroke", page) { it.id.toLong() }.map { PageElement(it.id.toLong(), NoteObjectCodec.encode(it.toPayload())) },
    images = imageObjects.firstOfEachId("image", page) { it.id }.map { PageElement(it.id, NoteObjectCodec.encode(it.toPayload())) },
    math = mathWidgets.firstOfEachId("math", page) { it.id }.map { PageElement(it.id, it.toPageMathPayload()) },
)

/** As a loaded note does: of repeated IDs the first counts. */
private fun <T> List<T>.firstOfEachId(what: String, page: PageContentData, id: (T) -> Long): List<T> {
    val distinct = distinctBy(id)
    if (distinct.size != size) Log.w(TAG, "page ${page.pageId} repeats ${size - distinct.size} $what IDs")
    return distinct
}

internal fun PageContentData.toPageMeta() = PageMeta(
    kind = when (pageKind) {
        NotePageKind.STANDARD -> PageKind.STANDARD
        NotePageKind.PDF -> PageKind.PDF
    },
    width = pageSize.width,
    height = pageSize.height,
    background = background.toObject(),
    createdAt = createdAt,
)

internal fun List<PageContentData>.toPageListObject() =
    PageListObject(pages = sortedBy(PageContentData::pageIndex).map { PageListEntry(it.pageId, it.createdAt) })

internal fun noteMetaObject(defaults: NotePageDefaults, branches: List<NoteBranchMeta>) = NoteMetaObject(
    defaultWidth = defaults.defaultPageSize.width,
    defaultHeight = defaults.defaultPageSize.height,
    defaultBackground = defaults.defaultBackground.toObject(),
    branches = branches.map { BranchInfo(it.branchId, it.displayName, it.createdAt, it.sourceBranchId, it.icon, it.color) },
)

/** The workspace of [stored], a math source as its store reads it; null when it is as a note's first one is. */
internal fun noteMathObject(stored: MathSnapshot?): NoteMathObject? {
    if (stored == null) return null
    val normalized = stored.normalizedWorkspace()
    return if (normalized == EMPTY_WORKSPACE) null else NoteMathObject(payload = proto.encodeToByteArray(MathSnapshot.serializer(), normalized))
}

/** A page's content as the page store takes it, on page [pageId] at [pageIndex]. */
internal class NotePageContent(
    val page: PageContentData,
    val strokes: List<StrokeData>,
    val images: List<ImageObjectData>,
    val math: List<MathWidget>,
)

/** Throws [NoteObjectFormatException] for content that this app would not have encoded like this. */
internal fun PageObject.toPageContent(pageId: Long, pageIndex: Int): NotePageContent = asStored { toContent(pageId, pageIndex) }

private fun PageObject.toContent(pageId: Long, pageIndex: Int) = NotePageContent(
    page = PageContentData(
        pageId = pageId,
        pageIndex = pageIndex,
        pageKind = when (meta.kind) {
            PageKind.STANDARD -> NotePageKind.STANDARD
            PageKind.PDF -> NotePageKind.PDF
        },
        pageSize = PageSizeData(meta.width, meta.height),
        background = meta.background.toStored(),
        createdAt = meta.createdAt,
    ),
    strokes = strokes.map { NoteObjectCodec.decodeStroke(it.payload).toStored(Math.toIntExact(it.id), pageId, pageIndex) },
    images = images.map { NoteObjectCodec.decodeImage(it.payload).toStored(it.id, pageId, pageIndex) },
    math = math.map { element ->
        decodeMath(element.payload, { proto.decodeFromByteArray(MathWidgetData.serializer(), it).copy(id = element.id).toMathWidget() }) { it.toPageMathPayload() }
            .copy(notePageId = pageId, pageIndex = notePageIndexToStoredMathPageIndex(pageIndex))
    },
)

/** Throws [NoteObjectFormatException] for defaults that a note cannot have. */
internal fun NoteMetaObject.toPageDefaults(): NotePageDefaults =
    asStored { NotePageDefaults(PageSizeData(defaultWidth, defaultHeight), defaultBackground.toStored()) }

/** The codec knows the form of an object, the stored classes which values it may have. */
private inline fun <T> asStored(convert: () -> T): T = try {
    convert()
} catch (e: IllegalArgumentException) {
    throw NoteObjectFormatException("not storable: ${e.message}", e)
} catch (e: ArithmeticException) {
    throw NoteObjectFormatException("an ID out of range", e)
}

/**
 * For a math source store to write, which gives it the note's own source identity. Throws
 * [NoteObjectFormatException] as [toPageContent] does.
 */
internal fun NoteMathObject.toMathSnapshot(): MathSnapshot =
    decodeMath(payload, { proto.decodeFromByteArray(MathSnapshot.serializer(), it) }) { noteMathObject(it)?.payload }

/** The codec checks everything but math payloads, whose form only the app knows. */
private fun <T> decodeMath(payload: ByteArray, read: (ByteArray) -> T, encode: (T) -> ByteArray?): T {
    val (value, again) = try {
        read(payload).let { it to encode(it) }
    } catch (e: IllegalArgumentException) {
        // SerializationException is one too.
        throw NoteObjectFormatException("malformed math: ${e.message}", e)
    } catch (e: IndexOutOfBoundsException) {
        throw NoteObjectFormatException("math is cut short", e)
    }
    if (!payload.contentEquals(again)) throw NoteObjectFormatException("math not in the canonical encoding")
    return value
}

private fun PageBackgroundData.toObject(): PageBackground = withLegacyCornellAsBlank().run {
    PageBackground(
        kind = when (kind) {
            PageBackgroundKind.BLANK, PageBackgroundKind.CORNELL -> BackgroundKind.BLANK
            PageBackgroundKind.LINED -> BackgroundKind.LINED
            PageBackgroundKind.GRID -> BackgroundKind.GRID
            PageBackgroundKind.DOT -> BackgroundKind.DOT
            PageBackgroundKind.CUSTOM_IMAGE -> BackgroundKind.CUSTOM_IMAGE
            PageBackgroundKind.PDF_PAGE -> BackgroundKind.PDF_PAGE
        },
        templateId = templateId,
        params = params.map { (name, value) -> BackgroundParam(name, value) },
        assetPath = assetPath,
        pdfPageIndex = pdfSourcePageIndex,
        pdfWidth = pdfSourceWidth,
        pdfHeight = pdfSourceHeight,
        pdfMetricsVersion = pdfSourceMetricsVersion,
    )
}

private fun PageBackground.toStored() = PageBackgroundData(
    kind = when (kind) {
        BackgroundKind.BLANK -> PageBackgroundKind.BLANK
        BackgroundKind.LINED -> PageBackgroundKind.LINED
        BackgroundKind.GRID -> PageBackgroundKind.GRID
        BackgroundKind.DOT -> PageBackgroundKind.DOT
        BackgroundKind.CUSTOM_IMAGE -> PageBackgroundKind.CUSTOM_IMAGE
        BackgroundKind.PDF_PAGE -> PageBackgroundKind.PDF_PAGE
    },
    templateId = templateId,
    params = params.associate { it.name to it.value },
    assetPath = assetPath,
    pdfSourcePageIndex = pdfPageIndex,
    pdfSourceWidth = pdfWidth,
    pdfSourceHeight = pdfHeight,
    pdfSourceMetricsVersion = pdfMetricsVersion,
)

private fun StrokeData.toPayload() = StrokePayload(
    StrokeStyle(
        color = color,
        width = width,
        toolType = toolType,
        penMode = penMode,
        epsilon = epsilon,
        unitLengthCm = strokeUnitLengthCm,
        space = when (coordinateSpace) {
            // As for math: they hold only for this device's page gap and the page's place in the note.
            StrokeCoordinateSpace.DocumentGlobal -> throw IllegalArgumentException("stroke $id is in document coordinates: drawn by an older version")
            StrokeCoordinateSpace.PageLocal -> StrokeSpace.PAGE
        },
        minPressure = pressureResponse.minPressure,
        maxPressure = pressureResponse.maxPressure,
        minWidthRatio = pressureResponse.minWidthRatio,
    ),
    StrokeColumns(
        x = FloatArray(points.size) { points[it].x },
        y = FloatArray(points.size) { points[it].y },
        pressure = FloatArray(points.size) { points[it].p },
        time = LongArray(points.size) { points[it].t },
        tilt = FloatArray(points.size) { points[it].tiltRadians },
        orientation = FloatArray(points.size) { points[it].orientationRadians },
    ),
)

private fun StrokePayload.toStored(id: Int, pageId: Long, pageIndex: Int) = StrokeData(
    id = id,
    points = List(columns.size) {
        PointData(columns.x[it], columns.y[it], columns.pressure[it], columns.time[it], columns.tilt[it], columns.orientation[it])
    },
    color = style.color,
    width = style.width,
    toolType = style.toolType,
    penMode = style.penMode,
    epsilon = style.epsilon,
    strokeUnitLengthCm = style.unitLengthCm,
    pageIndex = pageIndex,
    pageId = pageId,
    coordinateSpace = when (style.space) {
        StrokeSpace.DOCUMENT -> throw NoteObjectFormatException("stroke $id is in document coordinates")
        StrokeSpace.PAGE -> StrokeCoordinateSpace.PageLocal
    },
    pressureResponse = PressureResponse(style.minPressure, style.maxPressure, style.minWidthRatio),
)

private fun ImageObjectData.toPayload() = ImagePayload(
    sourcePath, xOnPage, yOnPage, width, height, intrinsicWidth, intrinsicHeight, rotationDegrees,
    crop.left, crop.top, crop.right, crop.bottom,
)

private fun ImagePayload.toStored(id: Long, pageId: Long, pageIndex: Int) = ImageObjectData(
    id = id, pageIndex = pageIndex, pageId = pageId, sourcePath = sourcePath,
    xOnPage = x, yOnPage = y, width = width, height = height,
    intrinsicWidth = intrinsicWidth, intrinsicHeight = intrinsicHeight, rotationDegrees = rotationDegrees,
    crop = ImageCropRect(cropLeft, cropTop, cropRight, cropBottom),
)

private fun MathWidget.toPageMathPayload(): ByteArray {
    // Document coordinates hold only for this device's page gap and the page's place in the note.
    require(!isRenderableOnMainNote() || pagePlacement != null) { "math widget $id has no place on its page: saved by an older version" }
    val data = toNormalizedData()
    return proto.encodeToByteArray(
        MathWidgetData.serializer(),
        data.copy(id = 0L, pageIndex = 0, notePageId = null, preciseGeoObjects = data.preciseGeoObjects.map { it.withoutBareMetadata() }),
    )
}

/**
 * A shape on a page gets metadata with a random ID when its first exact value is computed, on every
 * device another one. Without anything else in it, it is as good as none.
 */
private fun PreciseMathGeoObjectData.withoutBareMetadata(): PreciseMathGeoObjectData = when (this) {
    is PreciseMathGeoObjectData.Point -> copy(metadata = metadata?.unlessBare())
    is PreciseMathGeoObjectData.LineSegment -> copy(metadata = metadata?.unlessBare())
    is PreciseMathGeoObjectData.Circle -> copy(metadata = metadata?.unlessBare())
    is PreciseMathGeoObjectData.FunctionGraph -> copy(metadata = metadata?.unlessBare())
    is PreciseMathGeoObjectData.Curve -> copy(metadata = metadata?.unlessBare())
}

private fun MathObjectMetadata.unlessBare(): MathObjectMetadata? = takeIf { it != MathObjectMetadata(it.id) }

/**
 * What the user made of this widget: no legacy copies, nothing that loading computes again, nothing that
 * names this device's math source, and no copy of the workspace content an embed shows.
 */
private fun MathWidget.toNormalizedData(): MathWidgetData {
    val data = toSnapshot()
    val normalized = data.copy(
        geoObjects = emptyList(),
        dependency = null,
        preciseGeoObjects = data.preciseGeoObjects.map { it.normalized() },
        preciseDependency = data.preciseDependency?.let { it.copy(scalarInputs = it.scalarInputs.normalized()) },
    )
    if (!isEmbedWidget() || !hasExplicitEmbedSource()) return normalized
    // What resolving the embed sets on every load; saved, it is only a copy.
    return normalized.copy(
        preciseGeoObjects = emptyList(),
        embedSourceWidgetIds = emptyList(),
        embedSourceWorkspacePageIndex = data.embedSourceWorkspacePageIndex.takeIf { workspaceId == null || workspacePageId == null },
        gridVisible = true,
        axisVisible = true,
        backgroundColor = Color.WHITE,
    )
}

private fun PreciseMathGeoObjectData.normalized(): PreciseMathGeoObjectData = when (this) {
    is PreciseMathGeoObjectData.Point -> copy(metadata = metadata?.normalized(metadata.solutionValues()))
    is PreciseMathGeoObjectData.LineSegment -> copy(metadata = metadata?.normalized(tangentValues(metadata)))
    is PreciseMathGeoObjectData.Circle -> copy(metadata = metadata?.normalized())
    is PreciseMathGeoObjectData.FunctionGraph -> copy(metadata = metadata?.normalized())
    is PreciseMathGeoObjectData.Curve -> copy(
        parameterStart = parameterStart.normalized(),
        parameterEnd = parameterEnd.normalized(),
        metadata = metadata?.normalized(),
    )
}

/**
 * The exact values that come with the solution set of a zero, extremum or crossing point. Only a
 * change of the function computes them again, so another device would not have them. The coordinates
 * of a rotated or mirrored copy do come from a recipe, which loading computes.
 */
private fun MathObjectMetadata.solutionValues(): Map<String, MathDerivedValue> =
    if (solution == null || solution.status == MathSolutionStatus.NUMERIC) emptyMap()
    else canonicalValues("x", "y") - exactRecipes.flatMap { it.outputKeys }.toSet()

/** Likewise the slope of a tangent to a function, which also marks the line as one, and its point of tangency. */
private fun PreciseMathGeoObjectData.LineSegment.tangentValues(metadata: MathObjectMetadata): Map<String, MathDerivedValue> {
    if (FUNCTION_TANGENT_SLOPE_KEY !in metadata.derivedValues) return emptyMap()
    val slope = if (endX == startX) Double.NaN else (endY - startY) / (endX - startX)
    val exact = metadata.canonicalValues(FUNCTION_TANGENT_SLOPE_KEY).filterValues { it.projection.toBits() == slope.toBits() }
    if (exact.isNotEmpty()) return metadata.canonicalValues("startX", "startY") + exact
    // A vertical line has no exact slope, but its point can be exact. Loading may find one coordinate, not both.
    val point = metadata.canonicalValues("startX", "startY").takeIf {
        endX == startX && it["startX"]?.projection?.toBits() == startX.toBits() && it["startY"]?.projection?.toBits() == startY.toBits()
    }
    return point.orEmpty() + (FUNCTION_TANGENT_SLOPE_KEY to MathDerivedValue(slope, ""))
}

private fun MathObjectMetadata.canonicalValues(vararg keys: String): Map<String, MathDerivedValue> = buildMap {
    for (key in keys) {
        val value = derivedValues[key] ?: continue
        value.calculationFor(value.projection)?.let { put(key, MathDerivedValue.of(value.projection, it.copy(revision = 0))) }
    }
}

private fun MathSolutionInfo.normalized() = copy(excludedJson = excluded.map { it.canonicalJson() })

private fun MathCalculation.canonicalJson(): String = copy(revision = 0).json().toString()

private fun MathObjectMetadata.normalized(keptValues: Map<String, MathDerivedValue> = emptyMap()) = copy(
    rawInputs = rawInputs.inUtf8Order(),
    calculationJson = null,
    sourceId = "",
    widgetId = 0L,
    scalarInputs = scalarInputs.normalized(),
    derivedValues = keptValues.inUtf8Order(),
    solution = solution?.normalized(),
)

private fun Map<String, MathScalarInput>.normalized(): Map<String, MathScalarInput> =
    mapValues { it.value.normalized() }.inUtf8Order()

/** What a typed value means exactly is computed when it is typed, not when it is loaded. */
private fun MathScalarInput.normalized() = copy(calculationJson = calculation()?.canonicalJson())

/** Protobuf writes a map in its iteration order. */
private fun <T> Map<String, T>.inUtf8Order(): Map<String, T> = toSortedMap(NoteObjectCodec::compareUtf8)

private val EMPTY_WORKSPACE = MathSnapshot(
    workspaces = listOf(MathWorkspaceData(DEFAULT_MATH_WORKSPACE_ID, "Math", createdAt = 0L, updatedAt = 0L, orderIndex = 0)),
    workspacePages = listOf(MathWorkspacePageData(DEFAULT_MATH_WORKSPACE_PAGE_ID, DEFAULT_MATH_WORKSPACE_ID, orderIndex = 0, createdAt = 0L, updatedAt = 0L)),
)

/** The workspace as the note reads it, with what a source without workspaces or widget owners stands for filled in. */
private fun MathSnapshot.normalizedWorkspace() = MathSnapshot(
    workspaces = workspaces.ifEmpty { EMPTY_WORKSPACE.workspaces }.mapIndexed { index, workspace ->
        workspace.copy(createdAt = 0L, updatedAt = 0L, orderIndex = index, lastOpenedWorkspacePageId = null)
    },
    workspacePages = workspacePages.ifEmpty { EMPTY_WORKSPACE.workspacePages }.map { page ->
        val background = page.background?.withLegacyCornellAsBlank()
        page.copy(createdAt = 0L, updatedAt = 0L, background = background?.copy(params = background.params.inUtf8Order()))
    },
    // Every save moves the widgets of its page behind the others; only the order within a page is content.
    widgets = widgets.map { it.toMathWidget() }.filter { it.isWorkspaceWidgetForMathPage() }.map { widget ->
        widget.copy(
            storageRole = MathWidgetStorageRole.WORKSPACE,
            workspaceId = widget.workspaceId ?: DEFAULT_MATH_WORKSPACE_ID,
            workspacePageId = widget.workspacePageId ?: DEFAULT_MATH_WORKSPACE_PAGE_ID,
        )
    }.sortedWith(compareBy({ it.workspaceId }, { it.workspacePageId })).map { it.toNormalizedData() },
)
